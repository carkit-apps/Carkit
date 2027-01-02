package dev.ex5.carkit.ha;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 0.12.3: the climate from Home Assistant in a car that is switched off. No Android in it (HaLink is the Android side).
 *
 * A locked car is in usage mode 1 or 0, in which it has no climate and takes no write of it (seen on the car: the temperature
 * was handed over and nothing changed). So "climate on" and "Rapid Cooling on" first ask for usage mode 2, as keep-awake does,
 * wait until the climate can be used and has brought its last state back, and are written then. The car leaves that mode by itself
 * after about half an hour, and the climate stops with it.
 *
 * A temperature alone does not wake the car: it is kept for the next time the climate is switched on from Home Assistant.
 */
final class ClimateWake {
    /** The car brings the last state of its climate back in the first moments of mode 2. */
    static final long SETTLE_MS = 3_000;
    static final long GIVE_UP_MS = 20_000;
    static final long KEEP_TEMP_MS = 10 * 60_000L;
    static final String TEMP = "climate_temperature";

    interface Host {
        long elapsed();
        /** Whether the climate can be used now; null = not known. */
        Boolean usable();
        boolean inPark();
        /** Asks for usage mode 2; false = not handed over. */
        boolean wake();
        void write(String key, String value);
        void log(String line);
    }

    private final Host host;
    private final Map<String, String> pending = new LinkedHashMap<>();
    private String temp;
    private long tempAt, askedAt = -1, usableAt = -1;

    ClimateWake(Host host) { this.host = host; }

    /** Waiting for the car: tick() once a second. */
    boolean waiting() { return askedAt >= 0; }

    void command(String key, String value) {
        boolean start = value.equals("auto") || value.equals("ON"), isTemp = key.equals(TEMP);
        long now = host.elapsed();
        if (waiting()) {
            if (isTemp) keep(value, now); else pending.put(key, value);
            return;
        }
        if (!Boolean.FALSE.equals(host.usable())) {
            if (start) writeTemp(now);
            if (isTemp) temp = null;
            host.write(key, value);
            return;
        }
        if (isTemp) {
            keep(value, now);
            host.log("Home Assistant set: " + key + " = " + value + ": the car is off; kept for when the climate is switched on from Home Assistant in the next 10 min");
            return;
        }
        if (!start) { host.log("Home Assistant set: " + key + " = " + value + ": the car is off, and so is its climate"); return; }
        if (!host.inPark()) { host.log("Home Assistant set: " + key + " = " + value + ": NOT done: the car is off and can't be said to be in P"); return; }
        if (!host.wake()) { host.log("Home Assistant set: " + key + " = " + value + ": NOT done: no connection to the car's vehicle service"); return; }
        host.log("Home Assistant set: " + key + " = " + value + ": the car is off: usage mode 2 asked for first");
        pending.put(key, value);
        askedAt = now;
        usableAt = -1;
    }

    void tick() {
        if (!waiting()) return;
        long now = host.elapsed();
        if (!Boolean.TRUE.equals(host.usable())) {
            usableAt = -1;
            if (now - askedAt < GIVE_UP_MS) return;
            host.log("the car did not wake up for the climate within " + GIVE_UP_MS / 1000 + " s: NOT done: " + pending);
            pending.clear();
            askedAt = -1;
            return;
        }
        if (usableAt < 0) usableAt = now;
        if (now - usableAt < SETTLE_MS) return;
        askedAt = -1;
        writeTemp(now);
        for (Map.Entry<String, String> e : pending.entrySet()) host.write(e.getKey(), e.getValue());
        pending.clear();
    }

    /** The link to the car went: nothing is written later out of the blue. */
    void forget() {
        pending.clear();
        temp = null;
        askedAt = -1;
    }

    private void keep(String value, long now) { temp = value; tempAt = now; }

    private void writeTemp(long now) {
        if (temp != null && now - tempAt <= KEEP_TEMP_MS) host.write(TEMP, temp);
        temp = null;
    }
}

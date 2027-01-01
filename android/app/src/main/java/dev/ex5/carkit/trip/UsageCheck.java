package dev.ex5.carkit.trip;

import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.8.7: the car's usage mode from two sources side by side, for the log only, with no Android in it: the vehicle service's
 * (Vhal.USAGE_MODE, 0x2140751C: 1 to 5) and the MCU log's (McuUsage: 0, 1, 2, 11, 13), which stays the source of every
 * function. Up to 0.8.6 the first was read from a wrong property (0x2140741C, the touch sound) and taken for stuck. The
 * MCU log can be behind (its lines come at a change, and else about once a minute), so only a difference that lasts WARN_MS
 * is one.
 */
final class UsageCheck {
    static final long WARN_MS = 90_000;
    static final int UNKNOWN = McuUsage.UNKNOWN;

    interface Host { void log(String line); }

    private final Host host;
    private int service = UNKNOWN, mcu = UNKNOWN;       // both in the MCU's numbers
    private String raw = "";
    private long differsSince = -1;
    private boolean warned;
    private int warnings;

    UsageCheck(Host host) { this.host = host; }

    /** The vehicle service's value in the MCU's numbers; UNKNOWN for anything else. */
    static int toMcu(int value) {
        switch (value) {
            case Vhal.UM_ABANDONED: return McuUsage.ABANDONED;
            case Vhal.UM_INACTIVE: return McuUsage.INACTIVE;
            case Vhal.UM_CONVENIENCE: return McuUsage.CONVENIENCE;
            case Vhal.UM_ACTIVE: return McuUsage.ACTIVE;
            case Vhal.UM_DRIVING: return McuUsage.DRIVING;
            default: return UNKNOWN;
        }
    }

    /** A value of the vehicle service (elapsed ms). */
    void onService(int value, int status, long now) {
        String text = value + (status != 0 ? " status " + status : "");
        if (!text.equals(raw)) {
            int um = status == 0 ? toMcu(value) : UNKNOWN;
            host.log("car: usage mode of the vehicle service (0x2140751c) = " + text + (um == UNKNOWN ? " (not one Carkit knows)" : " = " + McuUsage.text(um))
                    + (raw.isEmpty() ? ", first value" : ", was " + raw) + "; the MCU log says " + (mcu == UNKNOWN ? "nothing yet" : String.valueOf(mcu)));
            raw = text;
            service = um;
        }
        compare(now);
    }

    /** A usage mode read from the MCU log. */
    void onMcu(int um, long now) {
        mcu = um;
        compare(now);
    }

    void onDisconnected() {
        service = mcu = UNKNOWN;
        raw = "";
        differsSince = -1;
        warned = false;
    }

    private void compare(long now) {
        if (service == UNKNOWN || mcu == UNKNOWN || service == mcu) {
            if (warned && service == mcu) host.log("usage mode: both sources say " + mcu + " again");
            differsSince = -1;
            warned = false;
            return;
        }
        if (differsSince < 0) differsSince = now;
        if (warned || now - differsSince < WARN_MS) return;
        warned = true;
        warnings++;
        host.log("WARNING: the usage mode differs for " + (now - differsSince) / 1000 + " s: the vehicle service says " + service + ", the MCU log " + mcu + " (Carkit goes by the MCU log)");
    }

    String raw() { return raw; }
    int warnings() { return warnings; }
}

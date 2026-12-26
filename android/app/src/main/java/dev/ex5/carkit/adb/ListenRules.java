package dev.ex5.carkit.adb;

/**
 * Where "ADB on request" listens (port 29090), with no Android in it (AdbKeepModule reads the Wi-Fi and binds).
 *
 * 0.7.2, from the car's log: Android Auto took the radio, the listener stopped ("not connected
 * to a Wi-Fi"), the home Wi-Fi came back without its address and got it 5 s later; the listener started
 * again only an hour later. Android's network callback had said "available" before the address, and nothing looked
 * again when the address came. The fix is the address's own event (AdbKeepModule's onLinkPropertiesChanged).
 *
 * 0.7.3: the timer is only a
 * safety net behind that event. It runs only while the mode is "on request", the Wi-Fi has an address and nothing is
 * listening (not home yet as far as Carkit can tell, the protection not known, or the port could not be opened); never
 * while listening, never off Wi-Fi. It looks again after 1 min, then 5 min, then every 15 min; any network event
 * starts that count again.
 */
public final class ListenRules {
    private ListenRules() { }

    /** The safety net's waits: the first, the second, then this last one over and over. */
    public static final long[] RECHECK_MS = { 60_000, 5 * 60_000, 15 * 60_000 };

    /** The wait before safety-net look number step (0 = the first after a network event). */
    public static long recheckMs(int step) {
        if (step < 0) step = 0;
        return RECHECK_MS[Math.min(step, RECHECK_MS.length - 1)];
    }

    /** What the Wi-Fi looks like now, as AdbKeepModule read it. */
    public static final class Wifi {
        /** The Wi-Fi's own IPv4 address ("" when none). */
        public String address = "";
        public boolean anyWifiAllowed;
        public boolean home;
        /** Connected, but home or not cannot be told (the name hidden, the protection not known yet). */
        public boolean unknown;
    }

    public static final class Decision {
        /** The address to listen on, "" for none. */
        public String address = "";
        public String why = "";
        /** On a Wi-Fi that counts (home, or any when allowed): an open window stays open. */
        public boolean counts;
        /** On request, on a Wi-Fi with an address, and not to listen: the safety net may look again. */
        public boolean recheck;
    }

    public static Decision decide(boolean requestMode, Wifi w) {
        Decision d = new Decision();
        if (!requestMode) {
            d.why = "the mode is not \"on request\"";
            return d;
        }
        boolean onWifi = w != null && w.address != null && !w.address.isEmpty();
        if (!onWifi) d.why = "not connected to a Wi-Fi";
        else if (w.anyWifiAllowed) { d.why = "on a Wi-Fi (any Wi-Fi is allowed)"; d.address = w.address; d.counts = true; }
        else if (w.home) { d.why = "on the home Wi-Fi"; d.address = w.address; d.counts = true; }
        else if (w.unknown) d.why = "on a Wi-Fi that cannot be told to be home or not";
        else d.why = "not on the home Wi-Fi";
        d.recheck = onWifi && d.address.isEmpty();
        return d;
    }

    /**
     * Whether the safety net looks again after this look: on request, on a Wi-Fi with an address, and not listening on
     * it (not to listen there, or the port could not be opened: a failed bind is retried with the same waits).
     */
    public static boolean recheckAfterBind(boolean requestMode, boolean onWifi, boolean listening) {
        return requestMode && onWifi && !listening;
    }
}

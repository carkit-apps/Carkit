package dev.ex5.carkit.night;

/**
 * The rules of "Night mode by sunrise and sunset", with no Android in them (NightModule is the Android side).
 *
 * What it does is what Custom Profiles' "Auto night/day mode based on sunrise/sunset" does: it writes the car's own
 * "day starts at" (CUSTOM_DAY_TIME) and "night starts at" (CUSTOM_NIGHT_TIME) times, local time as hour * 100 + minute,
 * from today's sunrise and sunset, each moved by its own offset in minutes. The car then switches its night mode by
 * those times (when its day/night setting uses them).
 *
 * When: when the app starts, when the display wakes up, when the place or the settings change, and once a day. It
 * writes only when the car's times differ from the ones wanted.
 *
 * Another writer: Custom Profiles writes the same two properties (at each of its starts). Before each write the car's
 * present times are compared with the ones Carkit wrote last; when they differ and Carkit did not write them, another
 * app (or someone on the car's screen) sets these times: Carkit stops writing, says so, and leaves them alone until the
 * function is switched off and on.
 */
public final class NightRules {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** How long a look waits for the car to send its present times before writing without comparing. */
    public static final long VALUE_WAIT_MS = 30_000;
    /** After a write, this long the car's times may still be on their way (one property after the other). */
    public static final long ECHO_MS = 10_000;

    public static final String T_VALUE_WAIT = "night-value-wait";

    public interface Host {
        long elapsed();
        /** Hands both times to the car. False when they could not be handed over. */
        boolean sendTimes(int day, int night);
        void log(String line);
        void save(Saved saved);
        void later(String timer, long delayMs);
        void cancel(String timer);
    }

    public static final class Config {
        public boolean on = false;
        /** Added to sunrise for "day starts at", and to sunset for "night starts at" (minutes, may be negative). */
        public int dayOffsetMin = 0, nightOffsetMin = 0;
    }

    /** Today's wanted times, worked out by the module from the place and the date. */
    public static final class Wanted {
        public boolean known;
        public int day = UNKNOWN, night = UNKNOWN;
        /** Where they come from, or why they are not known. */
        public String source = "";
    }

    /** What survives a restart. */
    public static final class Saved {
        /** The times Carkit wrote last (UNKNOWN: never). */
        public int lastDay = UNKNOWN, lastNight = UNKNOWN;
        public boolean stopped;
        public String stopWhy = "";
    }

    public static final class Status {
        public boolean on, connected, stopped;
        public int carDay = UNKNOWN, carNight = UNKNOWN, lastDay = UNKNOWN, lastNight = UNKNOWN;
        public Wanted wanted = new Wanted();
        public int writes;
        public String stopWhy = "";
    }

    private final Host host;
    private final Saved saved;
    private Config config;
    private Wanted wanted = new Wanted();
    private boolean connected;
    private int carDay = UNKNOWN, carNight = UNKNOWN;
    private String pending;
    private long lastWriteElapsed = Long.MIN_VALUE;
    private int writes;
    private String lastNote = "";

    public NightRules(Host host, Config config, Saved saved) {
        this.host = host;
        this.config = config;
        this.saved = saved;
    }

    public void start(Wanted w) {
        wanted = w;
        host.log("started: " + configText(config) + "; wanted " + wantedText(w)
                + (saved.lastDay != UNKNOWN ? "; Carkit last wrote " + hhmm(saved.lastDay) + " / " + hhmm(saved.lastNight) : "")
                + (saved.stopped ? "; STOPPED earlier: " + saved.stopWhy : ""));
        look("the app started");
    }

    public void onConnected() { connected = true; }

    public void onDisconnected() {
        connected = false;
        carDay = carNight = UNKNOWN;
    }

    public void setConfig(Config c) {
        Config was = config;
        config = c;
        if (was.on == c.on && was.dayOffsetMin == c.dayOffsetMin && was.nightOffsetMin == c.nightOffsetMin) return;
        host.log("settings: " + configText(c));
        if (c.on && !was.on && saved.stopped) {
            saved.stopped = false;
            saved.stopWhy = "";
            saved.lastDay = saved.lastNight = UNKNOWN;     // what is on the car now counts as the starting point
            host.save(saved);
            host.log("switched on again: Carkit writes the times again");
        }
        if (c.on) look("the settings were changed");
    }

    /** New wanted times (another place, another day, other offsets). */
    public void setWanted(Wanted w, String why) {
        boolean changed = w.known != wanted.known || w.day != wanted.day || w.night != wanted.night;
        wanted = w;
        if (changed) {
            host.log("wanted " + wantedText(w) + " (" + why + ")");
            look(why);
        }
    }

    public void onDisplayOn() { look("the display woke up"); }

    /** The car sent its present "day starts at" (day = true) or "night starts at" time. */
    public void onCarTime(boolean day, int value) {
        int prev = day ? carDay : carNight;
        if (day) carDay = value; else carNight = value;
        if (prev == value) return;
        host.log("car: " + (day ? "day starts at " : "night starts at ") + hhmm(value) + (prev == UNKNOWN ? "" : " (was " + hhmm(prev) + ")"));
        if (pending != null && carDay != UNKNOWN && carNight != UNKNOWN) run();
        else if (pending == null && config.on && !saved.stopped && saved.lastDay != UNKNOWN && carDay != UNKNOWN && carNight != UNKNOWN
                && host.elapsed() - lastWriteElapsed > ECHO_MS && (carDay != saved.lastDay || carNight != saved.lastNight)) {
            stop("the car's times changed to " + hhmm(carDay) + " / " + hhmm(carNight) + " after Carkit had written " + hhmm(saved.lastDay)
                    + " / " + hhmm(saved.lastNight) + ", not by Carkit");
        }
    }

    public void onTimer(String timer) {
        if (T_VALUE_WAIT.equals(timer) && pending != null) {
            if (!connected) {
                note("noconn", "no connection to the car; nothing done yet (" + pending + ")");
                return;
            }
            host.log("the car has not sent its present day and night times (0x21407201, 0x21407202) within "
                    + (VALUE_WAIT_MS / 1000) + " s: written without comparing (" + pending + ")");
            write(pending);
            pending = null;
        }
    }

    public Status status() {
        Status s = new Status();
        s.on = config.on;
        s.connected = connected;
        s.stopped = saved.stopped;
        s.stopWhy = saved.stopWhy;
        s.carDay = carDay;
        s.carNight = carNight;
        s.lastDay = saved.lastDay;
        s.lastNight = saved.lastNight;
        s.wanted = wanted;
        s.writes = writes;
        return s;
    }

    // ------------------------------------------------------------------ the rules

    private void look(String why) {
        if (!config.on) return;
        pending = why;
        if (connected && carDay != UNKNOWN && carNight != UNKNOWN) run();
        else host.later(T_VALUE_WAIT, VALUE_WAIT_MS);
    }

    private void run() {
        String why = pending;
        pending = null;
        host.cancel(T_VALUE_WAIT);
        if (why == null || !config.on) return;
        if (saved.stopped) {
            note("stopped", why + ": nothing written, Carkit stopped: " + saved.stopWhy);
            return;
        }
        if (!wanted.known) {
            note("unknown" + wanted.source, why + ": nothing written, " + wanted.source);
            return;
        }
        if (carDay == wanted.day && carNight == wanted.night) {
            note("same" + carDay + "/" + carNight, why + ": the car's times are already " + hhmm(carDay) + " / " + hhmm(carNight) + ", nothing to write");
            if (saved.lastDay == UNKNOWN) {
                saved.lastDay = carDay;
                saved.lastNight = carNight;
                host.save(saved);
            }
            return;
        }
        if (saved.lastDay != UNKNOWN && (carDay != saved.lastDay || carNight != saved.lastNight)) {
            stop("the car has " + hhmm(carDay) + " / " + hhmm(carNight) + ", but Carkit last wrote " + hhmm(saved.lastDay) + " / " + hhmm(saved.lastNight));
            return;
        }
        write(why);
    }

    private void write(String why) {
        if (!host.sendTimes(wanted.day, wanted.night)) {
            pending = why;
            host.log(why + ": the times could not be sent (no connection), tried again when the car answers");
            return;
        }
        saved.lastDay = wanted.day;
        saved.lastNight = wanted.night;
        host.save(saved);
        lastWriteElapsed = host.elapsed();
        writes++;
        lastNote = "";
        host.log("night mode times written: day starts at " + hhmm(wanted.day) + ", night starts at " + hhmm(wanted.night) + " (" + why + "; "
                + wanted.source + "; sent: 0x21407201 = " + wanted.day + ", 0x21407202 = " + wanted.night + ")");
    }

    private void stop(String what) {
        saved.stopped = true;
        saved.stopWhy = "another app sets these times (" + what + ")";
        host.save(saved);
        lastNote = "";
        host.log("STOPPED: " + saved.stopWhy + ". Carkit no longer writes them, until this function is switched off and on. "
                + "If Custom Profiles is installed, switch off its \"Auto night/day mode based on sunrise/sunset\" (or this one).");
    }

    private void note(String key, String line) {
        if (key.equals(lastNote)) return;
        lastNote = key;
        host.log(line);
    }

    // ------------------------------------------------------------------ text

    public static String hhmm(int v) {
        if (v == UNKNOWN) return "?";
        if (v < 0 || v > 2359 || v % 100 > 59) return "(" + v + ")";
        return String.format(java.util.Locale.US, "%02d:%02d", v / 100, v % 100);
    }

    static String configText(Config c) {
        return (c.on ? "on" : "off") + ", day starts " + signed(c.dayOffsetMin) + " min from sunrise, night starts " + signed(c.nightOffsetMin) + " min from sunset";
    }

    static String wantedText(Wanted w) {
        return w.known ? "day " + hhmm(w.day) + ", night " + hhmm(w.night) + " (" + w.source + ")" : "nothing (" + w.source + ")";
    }

    private static String signed(int v) { return v > 0 ? "+" + v : String.valueOf(v); }

    /** Minutes since local midnight as hour * 100 + minute, wrapped into the day. */
    public static int toHhmm(int minutesOfDay) {
        int m = ((minutesOfDay % 1440) + 1440) % 1440;
        return (m / 60) * 100 + m % 60;
    }
}

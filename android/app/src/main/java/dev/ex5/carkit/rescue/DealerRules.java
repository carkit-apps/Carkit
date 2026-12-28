package dev.ex5.carkit.rescue;

/**
 * The rules of the "Dealer visit" switch on the "ADB rescue" card, with no Android in them (DealerModule is the
 * Android side). Tried on the car: on (read back 0; the car's own service then allows ADB), and back
 * to USB sticks (read back 1).
 *
 * The car's USB socket has two modes, the car's SETTING_FUNC_USB_SWITCH (VHAL 0x21407628 = 557872680, int, area 0):
 * 0 = ADB over the cable (a laptop on the USB socket), 1 = USB sticks (the stick that opens ADB, EVCam's recordings).
 * the test car is at 1. For a dealer visit (or when ADB over the network is lost) the socket can be put in ADB cable
 * mode, so that a laptop with a cable still reaches the head unit; then USB sticks do not work until it is put back.
 *
 *   - Off (the default) and nothing owed: the socket is never touched, not even read for a decision.
 *   - Switched on: the socket is set to 0 the same way as the other car settings (one gRPC set, area 0), and read
 *     back from what the car sends: "confirmed" once the car reports 0. When the car does not report it within
 *     CONFIRM_MS, it is written again, at most MAX_WRITES times in all; then NOT CONFIRMED, and left as it is.
 *     While it stays on, each start of the head unit sets it again if the car reports 1 (the reminder stays up).
 *     If something else changes it back while it is on, that also counts against MAX_WRITES.
 *   - Switched off (or "Back to USB sticks"): the socket is set to 1 and read back the same way. Until the car
 *     confirms 1, this is owed (it survives a restart of the app); once confirmed, the socket is left alone again.
 */
public final class DealerRules {
    public static final int ADB_CABLE = 0, USB_STICKS = 1;
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** After connecting: how long to wait for the car's own value before writing anyway. */
    public static final long VALUE_WAIT_MS = 5_000;
    /** After a write: the car must report the new mode within this. */
    public static final long CONFIRM_MS = 5_000;
    /** Writes per request (switching on, switching off) and per start of the app. */
    public static final int MAX_WRITES = 3;

    public static final String T_VALUE = "dealer-value", T_CONFIRM = "dealer-confirm";

    public static final String OFF = "off", WAITING = "waiting", WRITING = "writing", CONFIRMED = "confirmed",
            NOT_CONFIRMED = "not-confirmed";

    private static final int NONE = -1;

    public interface Host {
        /** Writes the USB socket mode. False when the message could not be handed to the car's vehicle service. */
        boolean write(int mode);
        /** Remembers that putting the socket back to USB sticks is still owed (true) or done (false). */
        void saveOwed(boolean back);
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
    }

    public static final class Status {
        public boolean on, backOwed, connected;
        public int mode = UNKNOWN, writes, lastWritten = UNKNOWN;
        public String state = OFF;
        public long confirmedAt;
    }

    private final Host host;
    private boolean on, backOwed, connected;
    private int mode = UNKNOWN, writes, lastWritten = UNKNOWN;
    private String state = OFF;
    private long confirmedAt;
    private boolean waitingNoted;

    public DealerRules(Host host, boolean on, boolean backOwed) {
        this.host = host;
        this.on = on;
        this.backOwed = !on && backOwed;
        if (on || this.backOwed) state = WAITING;
    }

    public static String modeText(int mode) {
        return mode == ADB_CABLE ? "ADB cable (0)" : mode == USB_STICKS ? "USB sticks (1)" : mode == UNKNOWN ? "not known" : "unknown value " + mode;
    }

    /** What the socket should be set to now, or NONE: leave it alone. */
    private int target() { return on ? ADB_CABLE : backOwed ? USB_STICKS : NONE; }

    public void start() {
        if (on) host.log("Dealer visit is on: the USB socket is kept in ADB cable mode (USB sticks do not work)");
        else if (backOwed) host.log("putting the USB socket back to USB sticks is still owed from before: done once the car is reachable");
    }

    /** The switch (on) or "Back to USB sticks" (off). */
    public void setOn(boolean now, long at, String why) {
        if (now == on) return;
        on = now;
        writes = 0;
        waitingNoted = false;
        host.cancel(T_CONFIRM);
        if (now) {
            backOwed = false;
            host.saveOwed(false);
            host.log("Dealer visit switched on (" + why + "): setting the USB socket to ADB cable mode; USB sticks will not work");
        } else {
            backOwed = true;
            host.saveOwed(true);
            host.log("Dealer visit switched off (" + why + "): putting the USB socket back to USB sticks");
        }
        act(at);
    }

    public void onConnected(long at) {
        connected = true;
        if (target() == NONE) return;
        if (mode == UNKNOWN) {
            state = WAITING;
            host.later(T_VALUE, VALUE_WAIT_MS);
        } else {
            act(at);
        }
    }

    public void onDisconnected() {
        connected = false;
        mode = UNKNOWN;
        host.cancel(T_VALUE);
        host.cancel(T_CONFIRM);
        if (target() != NONE && !NOT_CONFIRMED.equals(state)) state = WAITING;
    }

    /** The car reports the socket's mode (on connecting, and whenever it changes). */
    public void onMode(int m, long at) {
        int was = mode;
        mode = m;
        int t = target();
        if (t == NONE) return;
        host.cancel(T_VALUE);
        if (m == t) {
            if (!CONFIRMED.equals(state) || was != m) confirm(at);
            return;
        }
        if (WRITING.equals(state)) return;            // the old value on its way: the confirmation timer decides
        if (CONFIRMED.equals(state) && on) {
            host.log("the USB socket was changed to " + modeText(m) + " by something else while Dealer visit is on (the car's own setting?)");
        }
        act(at);
    }

    public void onTimer(String timer, long at) {
        if (T_VALUE.equals(timer)) {
            if (target() == NONE || !WAITING.equals(state) || !connected) return;
            host.log("the car did not report the USB socket mode within " + (VALUE_WAIT_MS / 1000) + " s: writing anyway");
            act(at);
        } else if (T_CONFIRM.equals(timer)) {
            if (!WRITING.equals(state)) return;
            host.log("NOT CONFIRMED within " + (CONFIRM_MS / 1000) + " s: the car reports the USB socket as " + modeText(mode));
            state = WAITING;
            act(at);
        }
    }

    private void act(long at) {
        int t = target();
        if (t == NONE) { state = OFF; return; }
        if (!connected) {
            state = WAITING;
            if (!waitingNoted) {
                waitingNoted = true;
                host.log("no connection to the car's vehicle service: the USB socket is set once it is reachable");
            }
            return;
        }
        if (mode == t) { confirm(at); return; }
        if (writes >= MAX_WRITES) {
            if (!NOT_CONFIRMED.equals(state)) {
                state = NOT_CONFIRMED;
                host.log("NOT CONFIRMED: the USB socket was written " + writes + " times (" + modeText(t) + ") and the car still reports " + modeText(mode)
                        + ". Left as it is; switch Dealer visit off and on to try again");
            }
            return;
        }
        writes++;
        lastWritten = t;
        state = WRITING;
        host.later(T_CONFIRM, CONFIRM_MS);
        host.log("writing the USB socket mode: " + modeText(t) + " (write " + writes + " of at most " + MAX_WRITES + "); the car must report it within "
                + (CONFIRM_MS / 1000) + " s");
        if (!host.write(t)) host.log("the write could not be handed to the car's vehicle service");
    }

    private void confirm(long at) {
        host.cancel(T_CONFIRM);
        confirmedAt = at;
        if (on) {
            state = CONFIRMED;
            host.log("confirmed: the car reports the USB socket in " + modeText(ADB_CABLE) + " mode. A computer on the USB socket can use ADB; USB sticks do not work");
        } else {
            backOwed = false;
            host.saveOwed(false);
            state = OFF;
            host.log("confirmed: the car reports the USB socket back on " + modeText(USB_STICKS) + "; Carkit leaves it alone from now on");
        }
    }

    public Status status() {
        Status s = new Status();
        s.on = on;
        s.backOwed = backOwed;
        s.connected = connected;
        s.mode = mode;
        s.writes = writes;
        s.lastWritten = lastWritten;
        s.state = state;
        s.confirmedAt = confirmedAt;
        return s;
    }
}

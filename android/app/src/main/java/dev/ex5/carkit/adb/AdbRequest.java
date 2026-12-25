package dev.ex5.carkit.adb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import dev.ex5.carkit.core.Json;

/**
 * "ADB on request": the protocol on TCP port 29090, with no Android in it (AdbRequestServer is the socket side,
 * AdbKeeper keeps adb_enabled as the window says). The laptop's side is
 * Carstick's AdbGate and Carkit's tools\adb-open.ps1; do not change the protocol without them.
 *
 *   car:    {"app":"carkit","v":1,"nonce":"<32 hex>"}               random, single use, valid NONCE_MS
 *   laptop: {"op":"open"|"extend"|"close"|"status","minutes":N,"mac":"<64 hex>"}
 *           mac = lower-case hex HMAC-SHA256(secret, nonce + "|" + op + "|" + minutes)
 *   car:    {"ok":true,"open":b,"until":<epoch ms or 0>,"port":5566}  or  {"ok":false,"error":"<short text>"}
 *           then the connection is closed.
 *
 *   - minutes is clamped to 1..240; 0 or absent means the default window (windowMin);
 *   - open: the window runs from now for minutes; extend: until = the later of the present end and now + minutes
 *     (opens one when none is open); close: ends it now; status: only reports;
 *   - "open" and "until" report the request window only: until = 0 when no window is open, also when ADB is open
 *     for another reason (the USB stick, another mode). Carstick relies on that;
 *   - after MAX_BAD bad macs everything is refused for LOCK_MS. Each failure is logged; the secret never is.
 */
public final class AdbRequest {
    public static final int PORT = 29090;
    public static final long NONCE_MS = 30_000;
    public static final int MAX_BAD = 5;
    public static final long LOCK_MS = 5 * 60_000;
    public static final int MIN_MINUTES = 1, MAX_MINUTES = 240;
    /** Longest line taken from the laptop. */
    public static final int MAX_LINE = 1024;

    public interface Host {
        long wall();
        /** 16 fresh random bytes (the nonce). */
        byte[] random16();
        /** The secret's bytes, or null when there is none (then every request is refused). */
        byte[] secret();
        /** The window's end now (epoch ms), 0 = closed. */
        long windowUntil();
        /** Sets the window's end (0 = close now); the keeper then sets adb_enabled. */
        void setWindow(long until, String why);
        /** Is ADB on request the mode in effect? */
        boolean active();
        int windowMin();
        /** The port ADB listens on (for the answer). */
        int adbPort();
        void log(String line);
    }

    /** One connection's challenge. */
    public static final class Challenge {
        public final String nonce;
        public final long at;
        boolean used;
        Challenge(String nonce, long at) { this.nonce = nonce; this.at = at; }
    }

    private final Host host;
    private int bad;
    private long lockedUntil;
    private int failures;
    private String lastRequest = "";

    public AdbRequest(Host host) { this.host = host; }

    public synchronized Challenge challenge() {
        return new Challenge(hex(host.random16()), host.wall());
    }

    /** The first line the car sends. */
    public static String helloLine(Challenge c) {
        return "{\"app\":\"carkit\",\"v\":1,\"nonce\":\"" + c.nonce + "\"}";
    }

    /** The laptop's line (without its "\n"), from the address "from": the answer line (without "\n"). */
    public synchronized String handle(Challenge c, String line, String from) {
        long now = host.wall();
        if (lockedUntil != 0 && now >= lockedUntil) {
            lockedUntil = 0;
            bad = 0;
            host.log("the lock after wrong requests is over");
        }
        if (lockedUntil != 0) {
            failures++;
            return fail(from, "?", "locked for 5 min after wrong requests", "refused: locked until " + clock(lockedUntil));
        }
        if (!host.active()) return fail(from, "?", "ADB on request is not switched on", null);
        if (c == null || c.used) return fail(from, "?", "bad request", "the challenge was used already");
        c.used = true;
        if (now - c.at > NONCE_MS || now < c.at) return fail(from, "?", "too slow: the challenge expired", "the answer came " + ((now - c.at) / 1000) + " s after the challenge");
        if (line == null || line.length() > MAX_LINE) return fail(from, "?", "bad request", "the line is missing or too long");
        Map<String, Object> m = Json.parse(line);
        if (m == null) return fail(from, "?", "bad request", "not a JSON object");
        String op = Json.str(m, "op");
        if (!"open".equals(op) && !"extend".equals(op) && !"close".equals(op) && !"status".equals(op)) return fail(from, String.valueOf(op), "bad request", "unknown op");
        long minutesRaw = Json.num(m, "minutes", 0);
        String mac = Json.str(m, "mac");
        byte[] secret = host.secret();
        if (secret == null) return fail(from, op, "no secret on the car yet", null);
        if (mac == null || !mac.matches("[0-9a-fA-F]{64}")) return badMac(from, op, "the mac is missing or malformed");
        String expected = mac(secret, c.nonce, op, minutesRaw);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), mac.toLowerCase(Locale.US).getBytes(StandardCharsets.US_ASCII))) {
            return badMac(from, op, "wrong mac");
        }
        bad = 0;
        int minutes = clampMinutes(minutesRaw, host.windowMin());
        long until = host.windowUntil();
        if (until != 0 && until <= now) until = 0;
        String did;
        switch (op) {
            case "open":
                until = now + minutes * 60_000L;
                host.setWindow(until, "opened from " + from + " for " + minutes + " min");
                did = "open " + minutes + " min";
                break;
            case "extend":
                until = Math.max(until, now + minutes * 60_000L);
                host.setWindow(until, "extended from " + from + " to " + clock(until));
                did = "extend " + minutes + " min";
                break;
            case "close":
                until = 0;
                host.setWindow(0, "closed from " + from);
                did = "close";
                break;
            default:
                did = "status";
                break;
        }
        lastRequest = did + " from " + from + " at " + clock(now) + ": ok";
        host.log("request " + lastRequest + (until != 0 ? "; the window ends at " + clock(until) : "; no window open"));
        return "{\"ok\":true,\"open\":" + (until != 0) + ",\"until\":" + until + ",\"port\":" + host.adbPort() + "}";
    }

    /** The connection ended without a valid line (silence, a closed socket). Counted as a failure, not as a bad mac. */
    public synchronized void noAnswer(String from, String why) {
        failures++;
        lastRequest = "nothing valid from " + from + " at " + clock(host.wall()) + " (" + why + ")";
        host.log("request: " + lastRequest);
    }

    private String badMac(String from, String op, String why) {
        bad++;
        failures++;
        String text = why + " (" + bad + " of " + MAX_BAD + ")";
        if (bad >= MAX_BAD) {
            lockedUntil = host.wall() + LOCK_MS;
            text += "; everything is refused for " + (LOCK_MS / 60_000) + " min, until " + clock(lockedUntil);
        }
        lastRequest = op + " from " + from + " at " + clock(host.wall()) + ": REFUSED, " + why;
        host.log("request REFUSED from " + from + " (" + op + "): " + text);
        return error(bad >= MAX_BAD ? "locked for 5 min after wrong requests" : "wrong key");
    }

    private String fail(String from, String op, String error, String detail) {
        if (!error.startsWith("locked")) failures++;
        lastRequest = op + " from " + from + " at " + clock(host.wall()) + ": REFUSED, " + error;
        host.log("request REFUSED from " + from + ": " + error + (detail != null ? " (" + detail + ")" : ""));
        return error(error);
    }

    public static String error(String text) { return "{\"ok\":false,\"error\":" + Json.quote(text) + "}"; }

    public synchronized long lockedUntil() { return lockedUntil != 0 && host.wall() >= lockedUntil ? 0 : lockedUntil; }
    public synchronized int failures() { return failures; }
    public synchronized String lastRequest() { return lastRequest; }

    public static int clampMinutes(long minutes, int def) {
        if (minutes <= 0) minutes = def;
        return (int) Math.max(MIN_MINUTES, Math.min(MAX_MINUTES, minutes));
    }

    /** Lower-case hex HMAC-SHA256(secret, nonce + "|" + op + "|" + minutes). */
    public static String mac(byte[] secret, String nonce, String op, long minutes) {
        return hex(hmac(secret, (nonce + "|" + op + "|" + minutes).getBytes(StandardCharsets.UTF_8)));
    }

    public static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(message);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format(Locale.US, "%02x", x & 0xff));
        return s.toString();
    }

    public static byte[] unhex(String h) {
        if (h == null || h.length() % 2 != 0 || !h.matches("[0-9a-fA-F]*")) return null;
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    static String clock(long at) { return new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(at)); }
}

package dev.ex5.carkit.v05;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.adb.AdbRequest;
import dev.ex5.carkit.core.Json;

/** "ADB on request": the line protocol, as Carstick's AdbGate and tools\adb-open.ps1 speak it. */
public class AdbRequestTest {
    static final byte[] SECRET = new byte[32];
    static { for (int i = 0; i < 32; i++) SECRET[i] = (byte) i; }

    static final class Car implements AdbRequest.Host {
        long now = 1_800_000_000_000L;
        long until;
        boolean active = true;
        byte[] secret = SECRET;
        int n;
        final List<String> log = new ArrayList<>();
        final List<String> windows = new ArrayList<>();
        @Override public long wall() { return now; }
        @Override public byte[] random16() { byte[] b = new byte[16]; b[15] = (byte) ++n; return b; }
        @Override public byte[] secret() { return secret; }
        @Override public long windowUntil() { return until; }
        @Override public void setWindow(long u, String why) { until = u; windows.add(u + " " + why); }
        @Override public boolean active() { return active; }
        @Override public int windowMin() { return 30; }
        @Override public int adbPort() { return 5566; }
        @Override public void log(String line) { log.add(line); }
    }

    Car car;
    AdbRequest req;

    @Before public void setUp() { car = new Car(); req = new AdbRequest(car); }

    /** What the laptop sends for this challenge (the minutes as Carstick formats them: plain digits). */
    static String line(AdbRequest.Challenge c, String op, int minutes, byte[] secret) {
        return "{\"op\":\"" + op + "\",\"minutes\":" + minutes + ",\"mac\":\"" + AdbRequest.mac(secret, c.nonce, op, minutes) + "\"}";
    }

    Map<String, Object> ask(String op, int minutes) {
        AdbRequest.Challenge c = req.challenge();
        return Json.parse(req.handle(c, line(c, op, minutes, SECRET), "192.168.1.24"));
    }

    @Test public void hello_isTheAgreedLine() {
        AdbRequest.Challenge c = req.challenge();
        assertEquals("{\"app\":\"carkit\",\"v\":1,\"nonce\":\"" + c.nonce + "\"}", AdbRequest.helloLine(c));
        assertTrue(c.nonce.matches("[0-9a-f]{32}"));
    }

    @Test public void mac_isHmacSha256_ofNonceOpMinutes_lowerHex() {
        // RFC 4231-style check of the primitive: HMAC-SHA256("key", "The quick brown fox jumps over the lazy dog")
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
                AdbRequest.hex(AdbRequest.hmac("key".getBytes(StandardCharsets.US_ASCII), "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.US_ASCII))));
        assertEquals(AdbRequest.hex(AdbRequest.hmac(SECRET, "00000000000000000000000000000001|open|30".getBytes(StandardCharsets.US_ASCII))),
                AdbRequest.mac(SECRET, "00000000000000000000000000000001", "open", 30));
    }

    @Test public void open_extend_status_close() {
        Map<String, Object> a = ask("open", 30);
        assertEquals(Boolean.TRUE, a.get("ok"));
        assertEquals(Boolean.TRUE, a.get("open"));
        assertEquals(car.now + 30 * 60_000L, Json.num(a, "until", -1));
        assertEquals(5566, Json.num(a, "port", -1));
        car.now += 20 * 60_000L;
        Map<String, Object> e = ask("extend", 30);                 // Carstick extends every half window with the same minutes
        assertEquals(car.now + 30 * 60_000L, Json.num(e, "until", -1));
        Map<String, Object> e2 = ask("extend", 5);                 // never shortens
        assertEquals(car.now + 30 * 60_000L, Json.num(e2, "until", -1));
        Map<String, Object> s = ask("status", 30);
        assertEquals(Boolean.TRUE, s.get("open"));
        assertEquals(car.until, Json.num(s, "until", -1));
        Map<String, Object> c = ask("close", 30);
        assertEquals(Boolean.FALSE, c.get("open"));
        assertEquals(0, Json.num(c, "until", -1));
        assertEquals(0, car.until);
    }

    @Test public void status_withNoWindow_untilIsZero_evenIfAdbIsOpenOtherwise() {
        Map<String, Object> s = ask("status", 1);
        assertEquals(Boolean.TRUE, s.get("ok"));
        assertEquals(Boolean.FALSE, s.get("open"));
        assertEquals(0, Json.num(s, "until", -1));
        car.until = car.now - 1;                                   // a window that has ended
        Map<String, Object> s2 = ask("status", 1);
        assertEquals(0, Json.num(s2, "until", -1));
    }

    @Test public void extend_withNoWindow_opensOne() {
        Map<String, Object> e = ask("extend", 10);
        assertEquals(Boolean.TRUE, e.get("open"));
        assertEquals(car.now + 10 * 60_000L, Json.num(e, "until", -1));
    }

    @Test public void minutes_clamped_1to240_zeroIsTheDefault() {
        assertEquals(car.now + 240 * 60_000L, Json.num(ask("open", 999), "until", -1));
        assertEquals(car.now + 30 * 60_000L, Json.num(ask("open", 0), "until", -1));
        assertEquals(1, AdbRequest.clampMinutes(-5 + 6, 30));
        assertEquals(30, AdbRequest.clampMinutes(0, 30));
    }

    @Test public void wrongKey_fiveTimes_locksEverything_forFiveMinutes() {
        byte[] other = new byte[32];
        for (int i = 1; i <= 4; i++) {
            AdbRequest.Challenge c = req.challenge();
            Map<String, Object> r = Json.parse(req.handle(c, line(c, "open", 30, other), "10.0.0.9"));
            assertEquals(Boolean.FALSE, r.get("ok"));
            assertEquals("wrong key", Json.str(r, "error"));
        }
        AdbRequest.Challenge c = req.challenge();
        assertEquals("locked for 5 min after wrong requests", Json.str(Json.parse(req.handle(c, line(c, "open", 30, other), "10.0.0.9")), "error"));
        assertEquals("locked for 5 min after wrong requests", Json.str(ask("open", 30), "error"));     // the right key too
        assertEquals(0, car.until);
        car.now += AdbRequest.LOCK_MS;
        assertEquals(Boolean.TRUE, ask("open", 30).get("ok"));
        for (String l : car.log) assertFalse("the secret is never logged", l.contains(AdbRequest.hex(SECRET)));
    }

    @Test public void goodRequest_resetsTheBadCount() {
        byte[] other = new byte[32];
        for (int i = 0; i < 4; i++) { AdbRequest.Challenge c = req.challenge(); req.handle(c, line(c, "open", 30, other), "x"); }
        assertEquals(Boolean.TRUE, ask("status", 1).get("ok"));
        for (int i = 0; i < 4; i++) { AdbRequest.Challenge c = req.challenge(); req.handle(c, line(c, "open", 30, other), "x"); }
        assertEquals(Boolean.TRUE, ask("status", 1).get("ok"));
    }

    @Test public void challenge_singleUse_andExpires() {
        AdbRequest.Challenge c = req.challenge();
        String l = line(c, "open", 30, SECRET);
        assertEquals(Boolean.TRUE, Json.parse(req.handle(c, l, "x")).get("ok"));
        assertEquals("bad request", Json.str(Json.parse(req.handle(c, l, "x")), "error"));
        AdbRequest.Challenge d = req.challenge();
        car.now += AdbRequest.NONCE_MS + 1;
        assertEquals("too slow: the challenge expired", Json.str(Json.parse(req.handle(d, line(d, "open", 30, SECRET), "x")), "error"));
    }

    @Test public void shortPlainErrors() {
        AdbRequest.Challenge c = req.challenge();
        assertEquals("bad request", Json.str(Json.parse(req.handle(c, "nonsense", "x")), "error"));
        c = req.challenge();
        assertEquals("bad request", Json.str(Json.parse(req.handle(c, "{\"op\":\"reboot\",\"minutes\":1,\"mac\":\"00\"}", "x")), "error"));
        car.active = false;
        assertEquals("ADB on request is not switched on", Json.str(ask("open", 30), "error"));
        car.active = true;
        car.secret = null;
        c = req.challenge();
        assertEquals("no secret on the car yet", Json.str(Json.parse(req.handle(c, line(c, "open", 30, SECRET), "x")), "error"));
    }

    @Test public void hexRoundTrip() {
        assertEquals("00ff10", AdbRequest.hex(AdbRequest.unhex("00FF10")));
        assertEquals(null, AdbRequest.unhex("0g"));
    }
}

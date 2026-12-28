package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** What Carkit does with what the test for TLS found (0.8.7). */
public class TlsChoiceTest {
    private static TlsChoice.Now now(boolean tls, int port, TlsProbe.Result last) {
        TlsChoice.Now n = new TlsChoice.Now();
        n.host = "192.168.7.5";
        n.port = port;
        n.tls = tls;
        n.last = last;
        return n;
    }

    private static TlsProbe.Result found(String kind, int port) {
        TlsProbe.Result r = new TlsProbe.Result();
        r.kind = kind;
        r.host = "192.168.7.5";
        r.port = 1883;
        r.foundPort = port;
        r.why = "why";
        return r;
    }

    @Test public void switched_over_by_itself_only_for_a_trusted_certificate() {
        assertTrue(TlsChoice.switchOver(now(false, 1883, null), found(TlsProbe.TRUSTED, 8883), true));
        assertTrue("once after the update too", TlsChoice.switchOver(now(false, 1883, null), found(TlsProbe.TRUSTED, 8883), false));
        for (String k : new String[] { TlsProbe.OTHER_NAME, TlsProbe.SELF_SIGNED, TlsProbe.EXPIRED, TlsProbe.NOT_YET, TlsProbe.UNTRUSTED, TlsProbe.NO_TLS, TlsProbe.NO_ANSWER }) {
            assertFalse(k, TlsChoice.switchOver(now(false, 1883, null), found(k, 8883), true));
            assertFalse(k, TlsChoice.switchOver(now(true, 1883, null), found(k, 8883), true));
        }
    }

    @Test public void switched_off_by_hand_stays_off() {
        TlsChoice.Now n = now(false, 1883, found(TlsProbe.TRUSTED, 8883));
        n.offByHand = true;
        assertFalse(TlsChoice.switchOver(n, n.last, false));
        assertEquals("Not encrypted: you turned this off", TlsChoice.line(n));
        assertFalse(TlsChoice.problem(n));
        n.last = found(TlsProbe.SELF_SIGNED, 8883);
        assertEquals("", TlsChoice.offer(n));
    }

    @Test public void with_it_on_only_the_port_can_change() {
        assertTrue(TlsChoice.switchOver(now(true, 1883, null), found(TlsProbe.TRUSTED, 8883), false));
        assertFalse(TlsChoice.switchOver(now(true, 8883, null), found(TlsProbe.TRUSTED, 8883), false));
    }

    /** "This certificate and no other" is not given up because the connection failed; for another server it is. */
    @Test public void a_trusted_own_certificate_is_not_given_up_by_itself() {
        TlsProbe.Result r = found(TlsProbe.TRUSTED, 8883);
        r.why = "the server shows another certificate than the one you trusted";
        TlsChoice.Now n = now(true, 8883, r);
        n.pinned = true;
        assertFalse(TlsChoice.switchOver(n, r, false));
        assertTrue(TlsChoice.switchOver(n, r, true));
        assertTrue(TlsChoice.problem(n));
        assertEquals("On, but it doesn't work: the server shows another certificate than the one you trusted", TlsChoice.line(n));
        r.own = true;
        assertFalse(TlsChoice.problem(n));
        assertEquals("On · only with the certificate you trusted", TlsChoice.line(n));
    }

    @Test public void what_is_offered() {
        TlsProbe.Result r = found(TlsProbe.OTHER_NAME, 8883);
        r.names = "broker.example";
        assertEquals("", TlsChoice.offer(now(false, 1883, r)));
        assertTrue(TlsChoice.line(now(false, 1883, r)).contains("that name doesn't lead to 192.168.7.5"));
        r.useName = "broker.example";
        assertEquals(TlsChoice.USE_NAME, TlsChoice.offer(now(false, 1883, r)));
        assertEquals("Not encrypted yet: your server's certificate is for broker.example, not for 192.168.7.5", TlsChoice.line(now(false, 1883, r)));
        assertEquals(TlsChoice.TRUST, TlsChoice.offer(now(false, 1883, found(TlsProbe.SELF_SIGNED, 8883))));
        assertEquals("", TlsChoice.offer(now(false, 1883, found(TlsProbe.EXPIRED, 8883))));
        assertEquals("", TlsChoice.offer(now(false, 1883, null)));
        TlsChoice.Now n = now(false, 1883, r);
        n.testing = true;
        assertEquals("", TlsChoice.offer(n));
        assertTrue(TlsChoice.line(n).startsWith("Testing"));
    }

    @Test public void the_lines() {
        TlsProbe.Result r = found(TlsProbe.NO_TLS, 1883);
        r.why = "the server offers no TLS on this port";
        assertEquals("Not encrypted: your server offers no TLS", TlsChoice.line(now(false, 1883, r)));
        assertEquals("On, but it doesn't work: the server offers no TLS on this port", TlsChoice.line(now(true, 1883, r)));
        assertEquals("Not encrypted: why", TlsChoice.line(now(false, 1883, found(TlsProbe.EXPIRED, 8883))));
        assertEquals("On, but it doesn't work: why", TlsChoice.line(now(true, 8883, found(TlsProbe.EXPIRED, 8883))));
        assertEquals("Not encrypted. Not tested: why", TlsChoice.line(now(false, 1883, found(TlsProbe.NO_ANSWER, 1883))));
        assertTrue(TlsChoice.line(now(true, 8883, null)).startsWith("On · the server's certificate and its name are checked"));
        TlsChoice.Now self = now(true, 8883, null);
        self.bySelf = true;
        assertTrue(TlsChoice.line(self).startsWith("On · Carkit switched it on, because your server offers it."));
        TlsChoice.Now none = now(false, 1883, null);
        none.host = "";
        assertTrue(TlsChoice.line(none).startsWith("Tested by itself"));
    }
}

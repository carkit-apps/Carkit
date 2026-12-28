package dev.ex5.carkit.ha;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

import org.junit.Test;

/** TLS to the MQTT server against a local TLS server (0.8.7): the test (TlsProbe) and the connection itself (MqttClient). */
public class TlsTest {
    private static final String ADDRESS = "192.168.7.5";

    private static TlsProbe probe(Tls own, String... elsewhere) throws Exception {
        return new TlsProbe(SocketFactory.getDefault(), TlsCerts.dns(elsewhere), 1_500, own, TlsCerts.system());
    }

    private static TlsProbe.Result test(TlsCerts.Server s, String host, Tls own, String... elsewhere) throws Exception { return probe(own, elsewhere).run(host, new int[] { s.port }); }

    private static void quiet(TlsCerts.Server s) throws Exception {
        Thread.sleep(150);
        assertEquals("the test sends nothing after the handshake", 0, s.bytes().length);
    }

    /** The names the server was asked for; it notes them just after the handshake, on its own thread. */
    private static java.util.List<String> asked(TlsCerts.Server s) throws Exception {
        for (int i = 0; ; i++) {
            synchronized (s) { if (!s.asked.isEmpty() || i == 100) return new java.util.ArrayList<>(s.asked); }
            Thread.sleep(20);
        }
    }

    @Test public void a_trusted_certificate_for_the_name_entered() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "name")) {
            TlsProbe.Result r = test(s, "broker.example", null);
            assertEquals(r.why, TlsProbe.TRUSTED, r.kind);
            assertEquals(s.port, r.foundPort);
            assertFalse(r.own);
            quiet(s);
            assertEquals("the name is asked for (SNI)", Collections.singletonList("broker.example"), asked(s));
        }
    }

    @Test public void a_trusted_certificate_that_names_the_address() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "address")) {
            assertEquals(TlsProbe.TRUSTED, test(s, ADDRESS, null).kind);
            assertEquals("an address is not sent as a name", Collections.singletonList(""), asked(s));
        }
    }

    @Test public void a_wildcard_certificate() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "wild")) {
            assertEquals(TlsProbe.TRUSTED, test(s, "mqtt.home.example", null).kind);
            TlsProbe.Result r = test(s, ADDRESS, null);
            assertEquals(TlsProbe.OTHER_NAME, r.kind);
            assertEquals("*.home.example is no name to use", "", r.useName);
            assertEquals("*.home.example", r.names);
        }
    }

    /** The address is entered, the certificate is for a name. */
    @Test public void a_trusted_certificate_for_another_name() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "name")) {
            TlsProbe.Result r = test(s, ADDRESS, null);
            assertEquals(r.why, TlsProbe.OTHER_NAME, r.kind);
            assertEquals("broker.example", r.useName);
            assertEquals("the server's certificate is for broker.example, second.example, not for 192.168.7.5", r.why);
            quiet(s);
            r = test(s, ADDRESS, null, "broker.example");
            assertEquals("only a name that leads to the same address", "second.example", r.useName);
            r = test(s, ADDRESS, null, "broker.example", "second.example");
            assertEquals("", r.useName);
            assertEquals(TlsProbe.OTHER_NAME, r.kind);
        }
    }

    @Test public void a_self_signed_certificate_shows_its_fingerprint() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "self")) {
            TlsProbe.Result r = test(s, ADDRESS, null);
            assertEquals(r.why, TlsProbe.SELF_SIGNED, r.kind);
            assertEquals(Tls.fingerprint(TlsCerts.cert("self")), r.fingerprint);
            assertEquals("the server shows a certificate it made itself", r.why);
            // Android's own words come first when the name is wrong too (it looks at the name before the signer): the same text
            assertEquals("the server shows a certificate it made itself",
                    Tls.why(new java.security.cert.CertificateException("No subjectAltNames on the certificate match"), new X509Certificate[] { TlsCerts.cert("self") }, "broker.example", false, System.currentTimeMillis()));
            assertEquals(64, r.fingerprint.length());
            quiet(s);
            // trusted: exactly this one, whatever name or address
            r = test(s, ADDRESS, Tls.of(r.fingerprint, ""));
            assertEquals(TlsProbe.TRUSTED, r.kind);
            assertTrue(r.own);
            // another certificate of the same name
            s.show("self2");
            r = test(s, ADDRESS, Tls.of(Tls.fingerprint(TlsCerts.cert("self")), ""));
            assertEquals(TlsProbe.SELF_SIGNED, r.kind);
            assertEquals("the server shows another certificate than the one you trusted", r.why);
            assertEquals(Tls.fingerprint(TlsCerts.cert("self2")), r.fingerprint);
            // and a public one in its place is seen as trusted, but not by the user's choice
            s.show("name");
            r = test(s, "broker.example", Tls.of(Tls.fingerprint(TlsCerts.cert("self")), ""));
            assertEquals(TlsProbe.TRUSTED, r.kind);
            assertFalse(r.own);
        }
    }

    @Test public void an_authority_of_ones_own() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "stranger")) {
            TlsProbe.Result r = test(s, "broker.example", null);
            assertEquals(TlsProbe.UNTRUSTED, r.kind);
            assertEquals("the car does not know who signed the server's certificate (\"Unknown Authority\")", r.why);
            r = test(s, "broker.example", Tls.of("", TlsCerts.pem("foreign")));
            assertEquals(TlsProbe.TRUSTED, r.kind);
            assertTrue(r.own);
            assertEquals("its name counts there too", TlsProbe.UNTRUSTED, test(s, "wrong.example", Tls.of("", TlsCerts.pem("foreign"))).kind);
        }
    }

    @Test public void an_expired_certificate_and_a_wrong_clock() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "expired")) {
            TlsProbe.Result r = test(s, "broker.example", null);
            assertEquals(r.why, TlsProbe.EXPIRED, r.kind);
            assertTrue(r.why, r.why.startsWith("the server's certificate expired on ") && r.why.contains("the car's clock says"));
            s.show("early");
            r = test(s, "broker.example", null);
            assertEquals(r.why, TlsProbe.NOT_YET, r.kind);
            assertTrue(r.why, r.why.endsWith("is the clock right?"));
            quiet(s);
        }
    }

    @Test public void no_tls() throws Exception {
        try (TlsCerts.Server closes = new TlsCerts.Server(TlsCerts.Kind.CLOSES, null); TlsCerts.Server silent = new TlsCerts.Server(TlsCerts.Kind.SILENT, null)) {
            TlsProbe.Result r = test(closes, ADDRESS, null);
            assertEquals(TlsProbe.NO_TLS, r.kind);
            assertEquals("the server offers no TLS on this port", r.why);
            assertEquals("the first byte is a TLS handshake, not MQTT", 0x16, closes.bytes()[0]);
            r = test(silent, ADDRESS, null);
            assertEquals(TlsProbe.NO_TLS, r.kind);
            assertEquals("the server did not answer in an encrypted way", r.why);
            assertEquals(0x16, silent.bytes()[0]);
        }
    }

    @Test public void nobody_there() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        assertEquals(TlsProbe.NO_ANSWER, probe(null).run(ADDRESS, new int[] { port }).kind);
    }

    /** Port 1883 without TLS and 8883 with it: the better answer of the two counts. */
    @Test public void the_standard_port_for_tls_is_tried_as_well() throws Exception {
        try (TlsCerts.Server plain = new TlsCerts.Server(TlsCerts.Kind.CLOSES, null); TlsCerts.Server tls = new TlsCerts.Server(TlsCerts.Kind.TLS, "name")) {
            TlsProbe.Result r = probe(null).run("broker.example", new int[] { plain.port, tls.port });
            assertEquals(TlsProbe.TRUSTED, r.kind);
            assertEquals(plain.port, r.port);
            assertEquals(tls.port, r.foundPort);
            r = probe(null).run(ADDRESS, new int[] { plain.port, tls.port });
            assertEquals(TlsProbe.OTHER_NAME, r.kind);
            assertEquals(tls.port, r.foundPort);
        }
    }

    // ------------------------------------------------------------------ the connection itself

    private static final class Told implements MqttClient.Listener {
        final BlockingQueue<String> said = new LinkedBlockingQueue<>();
        @Override public void onConnected() { said.add("connected"); }
        @Override public void onFailed(String why, boolean refused) { said.add("failed: " + why); }
        @Override public void onLost(String why) { said.add("lost: " + why); }
        @Override public void onMessage(String t, byte[] p, boolean r) { }
        @Override public void onNote(String t) { }
        String next() throws Exception { return String.valueOf(said.poll(10, TimeUnit.SECONDS)); }
    }

    private static String connect(TlsCerts.Server s, String host, Tls trust) throws Exception {
        Told told = new Told();
        MqttClient c = new MqttClient(Runnable::run, told);
        MqttClient.Options o = new MqttClient.Options();
        o.host = host;
        o.port = s.port;
        o.tls = true;
        o.trust = trust;
        o.dns = TlsCerts.dns();
        o.user = "someone";
        o.password = "secret".getBytes(StandardCharsets.UTF_8);
        o.connectTimeoutMs = 1_500;
        c.connect(o);
        String said = told.next();
        c.close();
        return said;
    }

    private static boolean has(byte[] in, String what) { return new String(in, StandardCharsets.ISO_8859_1).contains(what); }

    @Test public void the_connection_is_made_encrypted_and_a_renewed_certificate_changes_nothing() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "name")) {
            Tls system = Tls.system(TlsCerts.system());
            assertEquals("connected", connect(s, "broker.example", system));
            assertTrue(has(s.bytes(), "secret"));
            s.show("renewed");
            assertFalse(Arrays.equals(TlsCerts.cert("name").getEncoded(), TlsCerts.cert("renewed").getEncoded()));
            assertEquals("connected", connect(s, "broker.example", system));
        }
    }

    @Test public void a_wrong_name_or_date_never_gets_the_password() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "name")) {
            assertEquals("failed: " + MqttClient.TLS_WHY + "the server's certificate is for broker.example, second.example, not for 192.168.7.5", connect(s, ADDRESS, Tls.system(TlsCerts.system())));
            s.show("expired");
            String said = connect(s, "broker.example", Tls.system(TlsCerts.system()));
            assertTrue(said, said.startsWith("failed: " + MqttClient.TLS_WHY + "the server's certificate expired on "));
            s.show("stranger");
            assertTrue(connect(s, "broker.example", Tls.system(TlsCerts.system())).contains("does not know who signed"));
            assertEquals(0, s.bytes().length);
        }
    }

    @Test public void a_trusted_own_certificate_and_no_other() throws Exception {
        try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, "self")) {
            Tls pin = Tls.of(Tls.fingerprint(TlsCerts.cert("self")), "");
            assertEquals("connected", connect(s, ADDRESS, pin));
            int sent = s.bytes().length;
            s.show("self2");
            assertEquals("failed: " + MqttClient.TLS_WHY + "the server shows another certificate than the one you trusted", connect(s, ADDRESS, pin));
            s.show("name");
            assertTrue("a public certificate is not it either", connect(s, "broker.example", pin).contains("another certificate"));
            assertEquals(sent, s.bytes().length);
        }
    }

    /** Once encrypted, never in the open: a server that stopped encrypting gets no MQTT at all. */
    @Test public void no_fall_back_to_an_open_connection() throws Exception {
        for (TlsCerts.Kind kind : new TlsCerts.Kind[] { TlsCerts.Kind.CLOSES, TlsCerts.Kind.SILENT }) {
            try (TlsCerts.Server s = new TlsCerts.Server(kind, null)) {
                String said = connect(s, "broker.example", Tls.system(TlsCerts.system()));
                assertTrue(said, said.startsWith("failed: " + MqttClient.TLS_WHY));
                assertEquals(0x16, s.bytes()[0]);
                assertFalse(has(s.bytes(), "someone") || has(s.bytes(), "secret"));
            }
        }
    }

    @Test public void words() throws Exception {
        assertEquals("AB:CD:EF", Tls.colons("ABCDEF"));
        assertTrue(Tls.isIp("192.168.1.2") && Tls.isIp("fe80::1"));
        assertFalse(Tls.isIp("192.example") || Tls.isIp("broker"));
        assertTrue(Tls.selfSigned(TlsCerts.cert("self")));
        assertFalse(Tls.selfSigned(TlsCerts.cert("name")));
        List<String> names = Tls.names(TlsCerts.cert("address"), 7);
        assertEquals(Collections.singletonList(ADDRESS), names);
        assertArrayEquals(new boolean[] { true, false, false }, new boolean[] { Tls.matches(TlsCerts.cert("wild"), "a.home.example"),
                Tls.matches(TlsCerts.cert("wild"), "a.b.home.example"), Tls.matches(TlsCerts.cert("wild"), "home.example") });
        assertEquals("no name at all", Tls.forWhom(TlsCerts.cert("self")));
    }
}

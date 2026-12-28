package dev.ex5.carkit.ha;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Carkit's own MQTT 3.1.1: the bytes it writes and reads, and the client against a small broker in this test. */
public class MqttTest {

    private static byte[] b(int... v) { byte[] r = new byte[v.length]; for (int i = 0; i < v.length; i++) r[i] = (byte) v[i]; return r; }

    // ------------------------------------------------------------------ the codec

    @Test public void remainingLength_encodings() {
        assertArrayEquals(b(0x30, 0), Mqtt.packet(0x30, new byte[0]));
        byte[] p = Mqtt.packet(0x30, new byte[127]);
        assertEquals(0x7F, p[1] & 0xFF);
        assertEquals(129, p.length);
        p = Mqtt.packet(0x30, new byte[128]);
        assertEquals(0x80, p[1] & 0xFF);
        assertEquals(0x01, p[2] & 0xFF);
        p = Mqtt.packet(0x30, new byte[16383]);
        assertEquals(0xFF, p[1] & 0xFF);
        assertEquals(0x7F, p[2] & 0xFF);
        p = Mqtt.packet(0x30, new byte[16384]);
        assertEquals(0x80, p[1] & 0xFF);
        assertEquals(0x80, p[2] & 0xFF);
        assertEquals(0x01, p[3] & 0xFF);
    }

    @Test public void connect_plain() {
        byte[] c = Mqtt.connect("c", 60, null, null, 1, true, null, null);
        assertArrayEquals(b(0x10, 13, 0, 4, 'M', 'Q', 'T', 'T', 4, 0x02, 0, 60, 0, 1, 'c'), c);
    }

    @Test public void connect_withWillUserAndPassword() {
        byte[] c = Mqtt.connect("id", 30, "t/s", "offline".getBytes(StandardCharsets.UTF_8), 1, true, "u", b('p', 'w'));
        // clean session 0x02, will 0x04, will QoS 1 0x08, will retain 0x20, password 0x40, user name 0x80
        assertEquals(0xEE, c[9] & 0xFF);
        assertEquals(30, c[11]);
        String tail = new String(c, 12, c.length - 12, StandardCharsets.ISO_8859_1);
        assertEquals("\0\2id\0\3t/s\0\7offline\0\1u\0\2pw", tail);
        // no user name: no password either (MQTT 3.1.1 forbids a password without a user name)
        byte[] d = Mqtt.connect("id", 30, null, null, 1, true, "", b('p'));
        assertEquals(0x02, d[9] & 0xFF);
    }

    @Test public void publish_qos1Retained_andParsedBack() throws Exception {
        byte[] p = Mqtt.publish("a/b", "on".getBytes(StandardCharsets.UTF_8), 1, true, 0x1234);
        assertEquals(0x33, p[0] & 0xFF);
        assertArrayEquals(b(0x33, 9, 0, 3, 'a', '/', 'b', 0x12, 0x34, 'o', 'n'), p);
        Mqtt.Packet k = Mqtt.read(new ByteArrayInputStream(p));
        Mqtt.Publish m = Mqtt.parsePublish(k);
        assertEquals("a/b", m.topic);
        assertEquals(1, m.qos);
        assertTrue(m.retain);
        assertEquals(0x1234, m.id);
        assertEquals("on", new String(m.payload, StandardCharsets.UTF_8));
        byte[] q = Mqtt.publish("x", new byte[0], 0, false, 0);
        assertArrayEquals(b(0x30, 3, 0, 1, 'x'), q);
        Mqtt.Publish e = Mqtt.parsePublish(Mqtt.read(new ByteArrayInputStream(q)));
        assertEquals(0, e.payload.length);
        assertFalse(e.retain);
    }

    @Test public void subscribe_puback_ping_disconnect() {
        assertArrayEquals(b(0x82, 8, 0, 7, 0, 3, 'a', '/', '+', 1), Mqtt.subscribe(7, new String[] { "a/+" }, 1));
        assertArrayEquals(b(0x40, 2, 0x01, 0x02), Mqtt.puback(0x0102));
        assertArrayEquals(b(0xC0, 0), Mqtt.pingreq());
        assertArrayEquals(b(0xE0, 0), Mqtt.disconnect());
    }

    @Test public void read_badInput() throws Exception {
        try { Mqtt.read(new ByteArrayInputStream(new byte[0])); fail(); } catch (EOFException expected) { }
        try { Mqtt.read(new ByteArrayInputStream(b(0x30, 5, 0))); fail(); } catch (EOFException expected) { }
        try { Mqtt.read(new ByteArrayInputStream(b(0x30, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F))); fail(); } catch (Mqtt.MqttException expected) { }
        try { Mqtt.read(new ByteArrayInputStream(b(0x30, 0xFF, 0xFF, 0x7F))); fail(); } catch (Mqtt.MqttException expected) { }   // 2 MB: refused
        try { Mqtt.parsePublish(Mqtt.read(new ByteArrayInputStream(b(0x30, 3, 0, 9, 'x')))); fail(); } catch (Mqtt.MqttException expected) { }
        try { Mqtt.parsePublish(Mqtt.read(new ByteArrayInputStream(b(0x36, 3, 0, 1, 'x')))); fail(); } catch (Mqtt.MqttException expected) { }   // QoS 3
    }

    @Test public void connack() throws Exception {
        assertEquals(0, Mqtt.connackCode(Mqtt.read(new ByteArrayInputStream(b(0x20, 2, 0, 0)))));
        assertEquals(5, Mqtt.connackCode(Mqtt.read(new ByteArrayInputStream(b(0x20, 2, 0, 5)))));
        assertTrue(Mqtt.connackText(4).contains("password"));
        try { Mqtt.connackCode(Mqtt.read(new ByteArrayInputStream(b(0xD0, 0)))); fail(); } catch (Mqtt.MqttException expected) { }
    }

    @Test public void topicPrefixes() {
        assertTrue(Mqtt.validTopicPrefix("carkit/ex5"));
        assertTrue(Mqtt.validTopicPrefix("homeassistant"));
        for (String bad : new String[] { "", "/a", "a/", "a//b", "a/+/b", "a/#", "a b", null }) assertFalse(String.valueOf(bad), Mqtt.validTopicPrefix(bad));
    }

    // ------------------------------------------------------------------ the client against a broker

    /** A broker for one connection: answers CONNECT with the code given, PUBACKs QoS 1, PINGRESPs if asked, records all. */
    static final class Broker implements Runnable {
        final ServerSocket server;
        final int code;
        volatile boolean answerPings = true;
        final List<Mqtt.Packet> got = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch disconnected = new CountDownLatch(1), closed = new CountDownLatch(1), published = new CountDownLatch(1);
        volatile Socket socket;
        volatile OutputStream out;
        final CountDownLatch ready = new CountDownLatch(1);

        Broker(int code) throws Exception {
            this.code = code;
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            Thread t = new Thread(this, "test-broker");
            t.setDaemon(true);
            t.start();
        }

        int port() { return server.getLocalPort(); }

        void send(byte[] p) throws Exception { synchronized (this) { out.write(p); out.flush(); } }

        @Override public void run() {
            try (Socket s = server.accept()) {
                socket = s;
                InputStream in = s.getInputStream();
                out = s.getOutputStream();
                ready.countDown();
                for (;;) {
                    Mqtt.Packet p = Mqtt.read(in);
                    got.add(p);
                    switch (p.type) {
                        case Mqtt.CONNECT: send(b(0x20, 2, 0, code)); if (code != 0) return; break;
                        case Mqtt.PUBLISH: {
                            Mqtt.Publish m = Mqtt.parsePublish(p);
                            if (m.qos == 1) send(Mqtt.puback(m.id));
                            published.countDown();
                            break;
                        }
                        case Mqtt.SUBSCRIBE: send(b(0x90, 3, p.body[0], p.body[1], 1)); break;
                        case Mqtt.PINGREQ: if (answerPings) send(b(0xD0, 0)); break;
                        case Mqtt.DISCONNECT: disconnected.countDown(); return;
                        default:
                    }
                }
            } catch (Exception e) {
                // the connection ended
            } finally {
                closed.countDown();
                try { server.close(); } catch (Exception ignored) { }
            }
        }

        int count(int type) { int n = 0; synchronized (got) { for (Mqtt.Packet p : got) if (p.type == type) n++; } return n; }
    }

    static final class Events implements MqttClient.Listener {
        final CountDownLatch connected = new CountDownLatch(1), failed = new CountDownLatch(1), lost = new CountDownLatch(1), message = new CountDownLatch(1);
        volatile String why, topic, payload;
        volatile boolean refused, retained;
        @Override public void onConnected() { connected.countDown(); }
        @Override public void onFailed(String w, boolean r) { why = w; refused = r; failed.countDown(); }
        @Override public void onLost(String w) { why = w; lost.countDown(); }
        @Override public void onMessage(String t, byte[] p, boolean r) { topic = t; payload = new String(p, StandardCharsets.UTF_8); retained = r; message.countDown(); }
        @Override public void onNote(String text) { }
    }

    static MqttClient.Options options(int port) {
        MqttClient.Options o = new MqttClient.Options();
        o.host = "127.0.0.1";
        o.port = port;
        o.clientId = "carkit-ex5";
        o.user = "carkit";
        o.password = "secret".getBytes(StandardCharsets.UTF_8);
        o.willTopic = "carkit/ex5/status";
        o.willPayload = "offline".getBytes(StandardCharsets.UTF_8);
        o.keepAliveSec = 60;
        o.connectTimeoutMs = 3000;
        return o;
    }

    @Test(timeout = 15_000) public void client_connectPublishReceiveAndDisconnectPolitely() throws Exception {
        Broker broker = new Broker(0);
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        assertFalse(c.publish("x", b(1), 1, true));          // not connected: refused, nothing kept
        c.connect(options(broker.port()));
        assertTrue(ev.connected.await(5, TimeUnit.SECONDS));
        assertTrue(c.connected());
        Mqtt.Packet connect = broker.got.get(0);
        assertEquals(Mqtt.CONNECT, connect.type);
        assertTrue(new String(connect.body, StandardCharsets.ISO_8859_1).contains("carkit/ex5/status"));
        assertTrue(c.subscribe(new String[] { "carkit/ex5/cmd/+" }, 1));
        assertTrue(c.publish("carkit/ex5/state/soc", "80.0".getBytes(StandardCharsets.UTF_8), 1, true));
        assertTrue(broker.published.await(5, TimeUnit.SECONDS));
        broker.send(Mqtt.publish("carkit/ex5/cmd/night_rule", "ON".getBytes(StandardCharsets.UTF_8), 1, false, 9));
        assertTrue(ev.message.await(5, TimeUnit.SECONDS));
        assertEquals("carkit/ex5/cmd/night_rule", ev.topic);
        assertEquals("ON", ev.payload);
        assertFalse(ev.retained);
        long deadline = System.currentTimeMillis() + 3000;
        while (broker.count(Mqtt.PUBACK) == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertEquals("the client acknowledges a QoS 1 message", 1, broker.count(Mqtt.PUBACK));
        c.disconnect();
        assertTrue(broker.disconnected.await(5, TimeUnit.SECONDS));
        assertFalse(c.connected());
        assertEquals("no callback after disconnect()", 1, ev.lost.getCount());
    }

    @Test(timeout = 15_000) public void client_disconnectRightAfterManyPublishes_theBrokerGetsThemAll() throws Exception {
        // As at the switch-off: 50 empty retained configs and states, then DISCONNECT at once. Closing the socket with
        // the broker's PUBACKs unread made TCP reset the connection, and the broker lost the last ones.
        Broker broker = new Broker(0);
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        c.connect(options(broker.port()));
        assertTrue(ev.connected.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 50; i++) assertTrue(c.publish("homeassistant/sensor/carkit_ex5/k" + i + "/config", new byte[0], 1, true));
        c.disconnect();
        assertTrue(broker.disconnected.await(5, TimeUnit.SECONDS));
        assertEquals(50, broker.count(Mqtt.PUBLISH));
    }

    @Test(timeout = 15_000) public void client_refused_saysSo() throws Exception {
        Broker broker = new Broker(5);
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        c.connect(options(broker.port()));
        assertTrue(ev.failed.await(5, TimeUnit.SECONDS));
        assertTrue(ev.refused);
        assertTrue(ev.why, ev.why.contains("not authorised"));
        assertFalse(c.connected());
    }

    @Test(timeout = 15_000) public void client_nobodyListening_failsNotRefused() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = s.getLocalPort(); }
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        c.connect(options(port));
        assertTrue(ev.failed.await(5, TimeUnit.SECONDS));
        assertFalse(ev.refused);
    }

    @Test(timeout = 15_000) public void client_brokerGone_isReportedLost() throws Exception {
        Broker broker = new Broker(0);
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        c.connect(options(broker.port()));
        assertTrue(ev.connected.await(5, TimeUnit.SECONDS));
        broker.socket.close();
        assertTrue(ev.lost.await(5, TimeUnit.SECONDS));
        assertFalse(c.connected());
        assertFalse(c.publish("x", b(1), 1, true));
    }

    @Test(timeout = 15_000) public void client_keepAlive_pingsWhenQuiet_andGivesUpOnASilentBroker() throws Exception {
        Broker broker = new Broker(0);
        broker.answerPings = false;
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        MqttClient.Options o = options(broker.port());
        o.keepAliveSec = 1;                                   // a read timeout of 0.5 s: dead after 1.5 s of silence
        c.connect(o);
        assertTrue(ev.connected.await(5, TimeUnit.SECONDS));
        assertTrue(ev.lost.await(6, TimeUnit.SECONDS));
        assertTrue(ev.why, ev.why.contains("no answer from the broker"));
        assertTrue(broker.count(Mqtt.PINGREQ) >= 1);
    }

    @Test(timeout = 15_000) public void client_close_endsWithoutDisconnect_soTheBrokerSendsTheWill() throws Exception {
        Broker broker = new Broker(0);
        Events ev = new Events();
        MqttClient c = new MqttClient(Runnable::run, ev);
        c.connect(options(broker.port()));
        assertTrue(ev.connected.await(5, TimeUnit.SECONDS));
        c.close();
        assertTrue(broker.closed.await(5, TimeUnit.SECONDS));
        assertEquals(0, broker.count(Mqtt.DISCONNECT));
        assertEquals(1, ev.lost.getCount());
    }
}

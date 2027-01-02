package dev.ex5.carkit.ha;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The few MQTT 3.1.1 packets the Home Assistant bridge needs, written and read by hand (OASIS MQTT 3.1.1, chapter 3).
 * No library: CONNECT (always a clean session, with a last will), CONNACK, PUBLISH (QoS 0 and 1), PUBACK, SUBSCRIBE,
 * SUBACK, PINGREQ, PINGRESP, DISCONNECT. No Android in it (desk-tested against hand-made bytes and a pretend broker).
 */
public final class Mqtt {
    private Mqtt() { }

    public static final int CONNECT = 1, CONNACK = 2, PUBLISH = 3, PUBACK = 4, SUBSCRIBE = 8, SUBACK = 9,
            UNSUBACK = 11, PINGREQ = 12, PINGRESP = 13, DISCONNECT = 14;
    /** A packet bigger than this is refused (the broker would only send it if someone published it to our topics). */
    public static final int MAX_PACKET = 256 * 1024;

    public static final class Packet {
        public int type, flags;
        public byte[] body = new byte[0];
    }

    public static final class Publish {
        public String topic;
        public byte[] payload;
        public int qos, id;
        public boolean retain, dup;
    }

    public static final class MqttException extends IOException {
        public MqttException(String message) { super(message); }
    }

    // ------------------------------------------------------------------ writing

    /**
     * CONNECT with a clean session (the broker keeps nothing for Carkit between connections: no queue), a keep-alive,
     * and a last will (published by the broker, retained, when the connection ends without a DISCONNECT).
     */
    public static byte[] connect(String clientId, int keepAliveSec, String willTopic, byte[] willPayload, int willQos, boolean willRetain,
                                 String user, byte[] password) {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        string(v, "MQTT");
        v.write(4);                                        // protocol level 4 = 3.1.1
        int flags = 0x02;                                  // clean session
        if (willTopic != null) flags |= 0x04 | ((willQos & 3) << 3) | (willRetain ? 0x20 : 0);
        boolean hasUser = user != null && !user.isEmpty();
        if (hasUser) {
            flags |= 0x80;
            if (password != null) flags |= 0x40;
        }
        v.write(flags);
        v.write((keepAliveSec >> 8) & 0xFF);
        v.write(keepAliveSec & 0xFF);
        string(v, clientId);
        if (willTopic != null) {
            string(v, willTopic);
            bytes(v, willPayload == null ? new byte[0] : willPayload);
        }
        if (hasUser) {
            string(v, user);
            if (password != null) bytes(v, password);
        }
        return packet(CONNECT << 4, v.toByteArray());
    }

    public static byte[] publish(String topic, byte[] payload, int qos, boolean retain, int id) {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        string(v, topic);
        if (qos > 0) { v.write((id >> 8) & 0xFF); v.write(id & 0xFF); }
        if (payload != null) v.write(payload, 0, payload.length);
        return packet((PUBLISH << 4) | ((qos & 3) << 1) | (retain ? 1 : 0), v.toByteArray());
    }

    public static byte[] puback(int id) {
        return packet(PUBACK << 4, new byte[] { (byte) (id >> 8), (byte) id });
    }

    public static byte[] subscribe(int id, String[] topics, int qos) {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        v.write((id >> 8) & 0xFF);
        v.write(id & 0xFF);
        for (String t : topics) { string(v, t); v.write(qos & 3); }
        return packet((SUBSCRIBE << 4) | 0x02, v.toByteArray());   // the flags of SUBSCRIBE are 0010
    }

    public static byte[] pingreq() { return new byte[] { (byte) (PINGREQ << 4), 0 }; }
    public static byte[] disconnect() { return new byte[] { (byte) (DISCONNECT << 4), 0 }; }

    static byte[] packet(int first, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length + 5);
        out.write(first);
        int len = body.length;
        do {
            int b = len % 128;
            len /= 128;
            if (len > 0) b |= 0x80;
            out.write(b);
        } while (len > 0);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static void string(ByteArrayOutputStream out, String s) { bytes(out, s.getBytes(StandardCharsets.UTF_8)); }

    private static void bytes(ByteArrayOutputStream out, byte[] b) {
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.write(b, 0, b.length);
    }

    // ------------------------------------------------------------------ reading

    /**
     * Reads one packet; EOFException when the connection ended between packets. A read timeout (SocketTimeoutException)
     * comes out of here only while waiting for a packet's first byte; inside a packet it is an MqttException.
     */
    public static Packet read(InputStream in) throws IOException {
        int first = in.read();
        if (first < 0) throw new EOFException("the broker closed the connection");
        try {
            return rest(in, first);
        } catch (java.net.SocketTimeoutException e) {
            throw new MqttException("the broker stopped in the middle of a packet");
        }
    }

    private static Packet rest(InputStream in, int first) throws IOException {
        int len = 0, mul = 1, n = 0;
        for (;;) {
            int b = in.read();
            if (b < 0) throw new EOFException("the connection ended inside a packet");
            len += (b & 0x7F) * mul;
            if ((b & 0x80) == 0) break;
            mul *= 128;
            if (++n >= 4) throw new MqttException("malformed remaining length");
        }
        if (len > MAX_PACKET) throw new MqttException("packet of " + len + " bytes refused");
        Packet p = new Packet();
        p.type = (first >> 4) & 0x0F;
        p.flags = first & 0x0F;
        p.body = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(p.body, off, len - off);
            if (r < 0) throw new EOFException("the connection ended inside a packet");
            off += r;
        }
        return p;
    }

    public static Publish parsePublish(Packet p) throws MqttException {
        if (p.type != PUBLISH || p.body.length < 2) throw new MqttException("not a PUBLISH");
        Publish m = new Publish();
        m.qos = (p.flags >> 1) & 3;
        m.retain = (p.flags & 1) != 0;
        m.dup = (p.flags & 8) != 0;
        if (m.qos == 3) throw new MqttException("QoS 3");
        int tl = ((p.body[0] & 0xFF) << 8) | (p.body[1] & 0xFF);
        int at = 2 + tl;
        if (at > p.body.length) throw new MqttException("topic longer than the packet");
        m.topic = new String(p.body, 2, tl, StandardCharsets.UTF_8);
        if (m.qos > 0) {
            if (at + 2 > p.body.length) throw new MqttException("no packet id");
            m.id = ((p.body[at] & 0xFF) << 8) | (p.body[at + 1] & 0xFF);
            at += 2;
        }
        m.payload = new byte[p.body.length - at];
        System.arraycopy(p.body, at, m.payload, 0, m.payload.length);
        return m;
    }

    /** CONNACK's return code: 0 = accepted. */
    public static int connackCode(Packet p) throws MqttException {
        if (p.type != CONNACK || p.body.length < 2) throw new MqttException("expected CONNACK, got packet type " + p.type);
        return p.body[1] & 0xFF;
    }

    /** The packet id of a PUBACK, SUBACK or UNSUBACK. */
    public static int packetId(Packet p) {
        return p.body.length < 2 ? -1 : ((p.body[0] & 0xFF) << 8) | (p.body[1] & 0xFF);
    }

    public static String connackText(int code) {
        switch (code) {
            case 0: return "accepted";
            case 1: return "refused: the broker does not speak MQTT 3.1.1";
            case 2: return "refused: client id not allowed";
            case 3: return "refused: the broker is not available";
            case 4: return "refused: wrong user name or password";
            case 5: return "refused: not authorised";
            default: return "refused (code " + code + ")";
        }
    }

    /** A topic Carkit may publish to: not empty, no wildcards, no NUL, at most 200 bytes, no leading or trailing "/". */
    public static boolean validTopicPrefix(String t) {
        if (t == null || t.isEmpty() || t.length() > 200) return false;
        if (t.startsWith("/") || t.endsWith("/") || t.contains("//")) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '+' || c == '#' || c == 0 || Character.isWhitespace(c)) return false;
        }
        return true;
    }
}

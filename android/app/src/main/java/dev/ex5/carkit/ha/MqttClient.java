package dev.ex5.carkit.ha;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.Executor;

import javax.net.SocketFactory;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * A small MQTT 3.1.1 client for the Home Assistant bridge: one connection at a time, one thread per connection (it
 * connects, then reads). Publishing happens on the caller's thread. No queue: a publish while not connected is
 * refused (returns false) and forgotten; a QoS 1 publish whose PUBACK never comes is not sent again (the session is
 * clean, so the broker keeps nothing either). The keep-alive is the reading thread's: when nothing has come for half
 * the keep-alive it sends PINGREQ, and when nothing has come for one and a half times the keep-alive the connection
 * is taken for dead. No timer, no alarm: while the head unit sleeps nothing runs, and the broker then publishes the
 * last will ("offline") by itself.
 *
 * Listener calls are handed to the given executor (the bridge's one worker thread), and only for the connection that
 * is current then.
 */
public final class MqttClient {
    public interface Listener {
        void onConnected();
        /** The connection never came up (refused: the broker answered with a refusal, such as a wrong password). */
        void onFailed(String why, boolean refused);
        /** A connection that was up has ended without disconnect() or close(). */
        void onLost(String why);
        void onMessage(String topic, byte[] payload, boolean retained);
        void onNote(String text);
    }

    public static final class Options {
        public String host = "";
        public int port = 1883;
        public boolean tls;
        /** For TLS: which certificate is accepted (0.8.7: Tls; the handshake checks the name as well). */
        public Tls trust;
        /** Names to addresses (on Android: over the Wi-Fi network, as the socket). */
        public Tls.Resolver dns = java.net.InetAddress::getAllByName;
        /** The plain socket (on Android: the Wi-Fi network's, so that it goes over the home Wi-Fi). */
        public SocketFactory sockets = SocketFactory.getDefault();
        public String clientId = "carkit";
        public String user;
        public byte[] password;
        public int keepAliveSec = 60;
        public String willTopic;
        public byte[] willPayload;
        public int connectTimeoutMs = 10_000;
    }

    private final Executor deliver;
    private final Listener listener;
    private volatile Session current;
    private int nextId = 1;

    public MqttClient(Executor deliver, Listener listener) {
        this.deliver = deliver;
        this.listener = listener;
    }

    /** Connects (in the background); the result comes as onConnected or onFailed. A connection there was is closed. */
    public void connect(Options o) {
        close();
        Session s = new Session(o);
        current = s;
        s.thread.start();
    }

    public boolean connected() { Session s = current; return s != null && s.up && !s.closing; }

    /** Publishes; false when not connected (then nothing is kept for later). */
    public boolean publish(String topic, byte[] payload, int qos, boolean retain) {
        Session s = current;
        if (s == null || !s.up || s.closing) return false;
        return s.write(Mqtt.publish(topic, payload, qos, retain, qos > 0 ? id() : 0));
    }

    public boolean subscribe(String[] topics, int qos) {
        Session s = current;
        if (s == null || !s.up || s.closing) return false;
        return s.write(Mqtt.subscribe(id(), topics, qos));
    }

    /**
     * Ends the connection the polite way (DISCONNECT: the broker does not publish the last will). No callback follows.
     * Everything written before it reaches the broker: the socket is half-closed and the broker's answers are read
     * until it closes its side (at most DRAIN_MS), because closing a socket with unread data in it makes TCP send a
     * reset, and a broker then drops what it had not read yet (seen with the empty configs of the switch-off).
     */
    public void disconnect() {
        Session s = current;
        current = null;
        if (s == null) return;
        if (s.up && s.write(Mqtt.disconnect())) {
            s.closing = true;
            Socket sock = s.socket;
            if (sock != null && !(sock instanceof SSLSocket)) {
                try { sock.shutdownOutput(); } catch (IOException | RuntimeException ignored) { }
            }
            if (Thread.currentThread() != s.thread) {
                try { s.thread.join(DRAIN_MS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
        s.shut();
    }

    private static final long DRAIN_MS = 2_000;

    /** Ends the connection at once (the broker publishes the last will). No callback follows. */
    public void close() {
        Session s = current;
        current = null;
        if (s != null) s.shut();
    }

    private synchronized int id() {
        int i = nextId;
        nextId = nextId >= 65535 ? 1 : nextId + 1;
        return i;
    }

    private final class Session implements Runnable {
        final Options o;
        final Thread thread;
        volatile Socket socket;
        volatile OutputStream out;
        volatile boolean up, closing;
        volatile long lastSend;

        Session(Options o) {
            this.o = o;
            this.thread = new Thread(this, "carkit-ha-mqtt");
            this.thread.setDaemon(true);
        }

        boolean write(byte[] packet) {
            OutputStream os = out;
            if (os == null) return false;
            try {
                synchronized (this) {
                    os.write(packet);
                    os.flush();
                }
                lastSend = System.currentTimeMillis();
                return true;
            } catch (IOException e) {
                shutSocket();          // the reading thread then ends and reports the loss
                return false;
            }
        }

        void shut() {
            closing = true;
            shutSocket();
        }

        private void shutSocket() {
            Socket s = socket;
            if (s != null) { try { s.close(); } catch (IOException ignored) { } }
        }

        private void post(final Runnable r) {
            deliver.execute(new Runnable() {
                @Override public void run() { if (current == Session.this) r.run(); }
            });
        }

        @Override public void run() {
            boolean refused = false;
            try {
                Socket s = Tls.connect(o.sockets, o.dns, o.host, o.port, o.connectTimeoutMs, new Tls.Watch() {
                    @Override public void trying(Socket t) throws IOException { socket = t; if (closing) throw new IOException("closed"); }
                });
                if (closing) return;
                if (o.tls) {
                    s = o.trust.open(s, o.host, o.port, o.connectTimeoutMs);
                    socket = s;
                    if (closing) return;
                }
                s.setTcpNoDelay(true);
                s.setSoTimeout(o.connectTimeoutMs);
                InputStream in = new BufferedInputStream(s.getInputStream());
                out = new BufferedOutputStream(s.getOutputStream());
                if (!write(Mqtt.connect(o.clientId, o.keepAliveSec, o.willTopic, o.willPayload, 1, true, o.user, o.password))) throw new EOFException("the connection ended");
                int code = Mqtt.connackCode(Mqtt.read(in));
                if (code != 0) {
                    refused = true;
                    throw new IOException("the broker " + Mqtt.connackText(code));
                }
                up = true;
                long half = Math.max(1, o.keepAliveSec) * 500L;
                s.setSoTimeout((int) half);
                post(new Runnable() { @Override public void run() { listener.onConnected(); } });
                int silent = 0;
                for (;;) {
                    Mqtt.Packet p;
                    try {
                        p = Mqtt.read(in);
                        silent = 0;
                    } catch (SocketTimeoutException e) {
                        if (closing) return;
                        if (++silent >= 3) throw new IOException("no answer from the broker for " + (3 * half / 1000) + " s");
                        write(Mqtt.pingreq());
                        continue;
                    }
                    if (System.currentTimeMillis() - lastSend >= half) write(Mqtt.pingreq());
                    handle(p);
                }
            } catch (IOException | RuntimeException e) {
                if (closing) return;
                final String why = why(e);
                final boolean r = refused;
                final boolean was = up;
                up = false;       // (before anyone is told: the listener may ask connected() at once)
                if (was) post(new Runnable() { @Override public void run() { listener.onLost(why); } });
                else post(new Runnable() { @Override public void run() { listener.onFailed(why, r); } });
            } finally {
                up = false;
                shutSocket();
            }
        }

        private void handle(Mqtt.Packet p) throws IOException {
            switch (p.type) {
                case Mqtt.PUBLISH: {
                    final Mqtt.Publish m = Mqtt.parsePublish(p);
                    if (m.qos == 1) write(Mqtt.puback(m.id));
                    if (m.qos == 2) {   // never asked for (Carkit subscribes with QoS 1): not taken
                        post(new Runnable() { @Override public void run() { listener.onNote("a QoS 2 message on " + m.topic + " was ignored"); } });
                        return;
                    }
                    post(new Runnable() { @Override public void run() { listener.onMessage(m.topic, m.payload, m.retain); } });
                    return;
                }
                case Mqtt.SUBACK:
                    for (int i = 2; i < p.body.length; i++) {
                        if ((p.body[i] & 0xFF) == 0x80) {
                            post(new Runnable() { @Override public void run() { listener.onNote("the broker REFUSED a subscription (its access list?): commands from Home Assistant cannot arrive"); } });
                            return;
                        }
                    }
                    return;
                default:
                    // PUBACK, PINGRESP, UNSUBACK: nothing to do (nothing is sent again, nothing waits for them)
            }
        }
    }

    /** How a reason that has to do with the encryption begins. */
    static final String TLS_WHY = "no encrypted connection: ";

    static String why(Throwable e) {
        if (e instanceof Tls.Refused) return TLS_WHY + e.getMessage();
        if (e instanceof UnknownHostException) return "the broker's name is not known (" + e.getMessage() + ")";
        if (e instanceof java.net.ConnectException) return "the broker does not answer (" + e.getMessage() + ")";
        if (e instanceof SocketTimeoutException) return "no answer in time";
        if (e instanceof SSLException) return TLS_WHY + e.getMessage();
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}

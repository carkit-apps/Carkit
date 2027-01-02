package dev.ex5.carkit.vhal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ConnectivityState;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.okhttp.OkHttpChannelBuilder;

/**
 * The connection to the car's vehicle service (gRPC, plain text, on localhost:40004): one stream that delivers every property change, one stream to set properties, and one call that asks
 * the service to send all current values. It keeps trying for as long as it runs; a car (or an emulator) without
 * the service just stays "not reachable".
 */
public final class VhalClient {

    public interface Listener {
        void onConnected();
        void onDisconnected(String why);
        void onValues(List<Proto.PropValue> values);
        /** The service's answer to a set. */
        void onSetStatus(int statusCode);
        /** Something worth a line in the log. */
        void onNote(String text);
    }

    private static final String SERVICE = "vhal_proto.VehicleServer";
    private static final MethodDescriptor<byte[], byte[]> STREAM = method("StartPropertyValuesStream", MethodDescriptor.MethodType.SERVER_STREAMING);
    private static final MethodDescriptor<byte[], byte[]> SET = method("SetProperty", MethodDescriptor.MethodType.BIDI_STREAMING);
    private static final MethodDescriptor<byte[], byte[]> SEND_ALL = method("SendAllPropertyValuesToStream", MethodDescriptor.MethodType.UNARY);
    private static final Metadata.Key<String> SESSION_ID = Metadata.Key.of("session_id", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> CLIENT_ID = Metadata.Key.of("client_id", Metadata.ASCII_STRING_MARSHALLER);
    private static final byte[] EMPTY = new byte[0];
    private static final long RETRY_FIRST_MS = 3000, RETRY_MAX_MS = 30000;
    /** With no value received yet, "send all values" is asked again after this long, then at doubling gaps. */
    private static final long ASK_AGAIN_FIRST_MS = 5000, ASK_AGAIN_MAX_MS = 60000;

    private final String host;
    private final int port;
    private final String clientName;
    private final Executor callbacks;
    private final Listener listener;

    private final Object lock = new Object();
    private final Object retryLock = new Object();
    private volatile boolean running;
    private volatile boolean connected;
    private Thread thread;
    private ManagedChannel channel;          // guarded by lock
    private ClientCall<byte[], byte[]> setCall;   // guarded by lock
    private Metadata headers;                // guarded by lock
    private CountDownLatch streamEnded;      // guarded by lock

    public VhalClient(String host, int port, String clientName, Executor callbacks, Listener listener) {
        this.host = host;
        this.port = port;
        this.clientName = clientName;
        this.callbacks = callbacks;
        this.listener = listener;
    }

    public void start() {
        synchronized (lock) {
            if (running) return;
            running = true;
            thread = new Thread(this::loop, "vhal-connect");
            thread.setDaemon(true);
            thread.start();
        }
    }

    public void stop() {
        Thread t;
        synchronized (lock) {
            running = false;
            t = thread;
            thread = null;
            if (streamEnded != null) streamEnded.countDown();
        }
        if (t != null) t.interrupt();
    }

    public boolean isConnected() { return connected; }

    /** Ends the wait before the next attempt, when there is one (after the head unit woke up, for instance). */
    public void retryNow() { synchronized (retryLock) { retryLock.notifyAll(); } }

    /**
     * Asks the vehicle service once more for all current values (they come through the stream as usual). Used only
     * when the Home Assistant bridge is switched on, so that it starts with the car's values; the same request is
     * made at every connection anyway.
     */
    public void askAll() {
        ManagedChannel ch;
        synchronized (lock) {
            if (!connected || channel == null) return;
            ch = channel;
        }
        try { sendAll(ch); } catch (RuntimeException e) { note("asking for all values failed: " + e); }
    }

    /**
     * Sets an integer property (area 0). False when there is no connection or the message could not be handed over, and
     * always false for what Carkit never writes (refused below).
     */
    public boolean setInt(int prop, int value) { return setInt(prop, value, 0); }

    /** 0.8.7: the same for one area of a property that has areas (the climate's power, area 5). */
    public boolean setInt(int prop, int value, int area) {
        if (refused(prop, String.valueOf(value))) return false;
        return send(Proto.setInt(prop, value, area));
    }

    /** 0.8.6: sets a float property (only the charging current, from Home Assistant). */
    public boolean setFloat(int prop, float value) {
        if (refused(prop, String.valueOf(value))) return false;
        return send(Proto.setFloat(prop, value));
    }

    /** 0.12.0: the same for one area (the set temperature, from Home Assistant). */
    public boolean setFloat(int prop, float value, int area) {
        if (refused(prop, String.valueOf(value))) return false;
        return send(Proto.setFloat(prop, value, area));
    }

    /** 0.12.0: closes the four side windows, from Home Assistant. The only write of a window there is; nothing here can open one. */
    public boolean closeWindows() {
        boolean ok = true;
        for (int area : Vhal.SIDE_WINDOWS) ok &= send(Proto.setInt(Vhal.WINDOW_POS, 0, area));
        return ok;
    }

    /**
     * What Carkit never writes, refused here, where every write of the app passes: TRIP_FUNC_RESET (0x212072A8; on the EX5
     * any write of it resets the Tripmeter; 0.7.1, NoTripmeterResetTest), and every property of the windows
     * (0.8.7, Vhal.isWindow; NoWindowWriteTest; 0.12.0: closeWindows() alone may close them).
     */
    private boolean refused(int prop, String value) {
        if (prop == Vhal.TRIP_FUNC_RESET) {
            note("REFUSED: a write of TRIP_FUNC_RESET (0x212072a8, the Tripmeter's reset) = " + value + "; Carkit never writes it");
            return true;
        }
        if (Vhal.isWindow(prop)) {
            note("REFUSED: a write of the window property 0x" + Integer.toHexString(prop) + " = " + value + "; Carkit only closes windows, never this way");
            return true;
        }
        return false;
    }

    private boolean send(byte[] message) {
        synchronized (lock) {
            if (!connected || channel == null) return false;
            try {
                if (setCall == null) openSetCall();
                setCall.sendMessage(message);
                return true;
            } catch (RuntimeException e) {
                note("set failed: " + e);
                setCall = null;
                return false;
            }
        }
    }

    private void loop() {
        long retry = RETRY_FIRST_MS;
        while (running) {
            String why = "stopped";
            CountDownLatch ended = new CountDownLatch(1);
            final String[] closed = { null };
            final boolean[] gotValues = { false };
            try {
                final ManagedChannel ch = OkHttpChannelBuilder.forAddress(host, port).usePlaintext().build();
                final ClientCall<byte[], byte[]> stream;
                synchronized (lock) {
                    channel = ch;
                    streamEnded = ended;
                    headers = new Metadata();
                    String session = UUID.randomUUID().toString();
                    headers.put(SESSION_ID, session);
                    headers.put(CLIENT_ID, clientName + "_" + session.substring(0, 8));
                    stream = ch.newCall(STREAM, CallOptions.DEFAULT);
                }
                watchState(ch);
                stream.start(new ClientCall.Listener<byte[]>() {
                    @Override public void onMessage(byte[] message) {
                        markConnected(ch);
                        try {
                            final List<Proto.PropValue> values = Proto.parseBatch(message);
                            if (!values.isEmpty()) {
                                gotValues[0] = true;
                                callbacks.execute(() -> listener.onValues(values));
                            }
                        } catch (Proto.ProtoException e) {
                            note("a message from the vehicle service could not be read: " + e.getMessage());
                        }
                        stream.request(1);
                    }

                    @Override public void onClose(Status status, Metadata trailers) {
                        closed[0] = describe(status);
                        ended.countDown();
                    }
                }, copyOf(headers));
                stream.sendMessage(EMPTY);
                stream.halfClose();
                stream.request(1);
                sendAll(ch);

                // The answer to "send all values" goes to the streams open at that moment. Should the service take
                // the request before it has registered this stream, nothing would come: ask again until values do.
                long askAgain = ASK_AGAIN_FIRST_MS;
                while (!ended.await(askAgain, TimeUnit.MILLISECONDS)) {
                    if (!running) break;
                    if (gotValues[0] || !connected) continue;
                    note("no values from the vehicle service yet: asking for all values again");
                    sendAll(ch);
                    askAgain = Math.min(ASK_AGAIN_MAX_MS, askAgain * 2);
                }
                if (closed[0] != null) why = closed[0];
                stream.cancel("closing", null);
            } catch (InterruptedException e) {
                why = "stopped";
            } catch (RuntimeException e) {
                why = e.toString();
            }

            boolean was;
            ManagedChannel ch;
            synchronized (lock) {
                was = connected;
                connected = false;
                if (setCall != null) { try { setCall.cancel("closing", null); } catch (RuntimeException ignored) { } setCall = null; }
                ch = channel;
                channel = null;
            }
            if (ch != null) {
                ch.shutdownNow();
                try { ch.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            }
            final String reason = why;
            if (was) retry = RETRY_FIRST_MS;
            callbacks.execute(() -> listener.onDisconnected(reason));
            if (!running) break;
            synchronized (retryLock) {
                try { retryLock.wait(retry); } catch (InterruptedException e) { break; }
            }
            retry = Math.min(RETRY_MAX_MS, retry * 2);
        }
    }

    /** Connected means the transport is up: a service that has nothing to send yet still counts. */
    private void watchState(final ManagedChannel ch) {
        ConnectivityState state;
        try { state = ch.getState(true); } catch (RuntimeException e) { return; }
        if (state == ConnectivityState.READY) markConnected(ch);
        if (state == ConnectivityState.SHUTDOWN) return;
        try { ch.notifyWhenStateChanged(state, () -> watchState(ch)); } catch (RuntimeException ignored) { }
    }

    private void markConnected(ManagedChannel ch) {
        synchronized (lock) {
            if (channel != ch || connected || !running) return;
            connected = true;
        }
        callbacks.execute(listener::onConnected);
    }

    private void sendAll(final ManagedChannel ch) {
        final ClientCall<byte[], byte[]> call = ch.newCall(SEND_ALL, CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS));
        Metadata h;
        synchronized (lock) { h = copyOf(headers); }
        call.start(new ClientCall.Listener<byte[]>() {
            @Override public void onClose(Status status, Metadata trailers) {
                if (status.isOk()) markConnected(ch);
                else if (status.getCode() != Status.Code.UNAVAILABLE && status.getCode() != Status.Code.CANCELLED) {
                    note("asking for all values failed: " + describe(status));
                }
            }
        }, h);
        call.sendMessage(EMPTY);
        call.halfClose();
        call.request(2);
    }

    /** Called with the lock held. */
    private void openSetCall() {
        final ClientCall<byte[], byte[]> call = channel.newCall(SET, CallOptions.DEFAULT);
        call.start(new ClientCall.Listener<byte[]>() {
            @Override public void onMessage(byte[] message) {
                int code;
                try { code = Proto.parseStatus(message); } catch (Proto.ProtoException e) { code = Integer.MIN_VALUE; }
                final int c = code;
                callbacks.execute(() -> listener.onSetStatus(c));
                call.request(1);
            }

            @Override public void onClose(Status status, Metadata trailers) {
                synchronized (lock) { if (setCall == call) setCall = null; }
                if (!status.isOk() && status.getCode() != Status.Code.CANCELLED) note("the set stream closed: " + describe(status));
            }
        }, copyOf(headers));
        call.request(1);
        setCall = call;
    }

    private void note(final String text) { callbacks.execute(() -> listener.onNote(text)); }

    private static Metadata copyOf(Metadata m) {
        Metadata c = new Metadata();
        c.merge(m);
        return c;
    }

    private static String describe(Status s) {
        String d = s.getDescription();
        Throwable cause = s.getCause();
        return s.getCode() + (d != null ? ": " + d : "") + (cause != null ? " (" + cause.getClass().getSimpleName() + ")" : "");
    }

    private static MethodDescriptor<byte[], byte[]> method(String name, MethodDescriptor.MethodType type) {
        return MethodDescriptor.<byte[], byte[]>newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(Bytes.INSTANCE)
                .setResponseMarshaller(Bytes.INSTANCE)
                .build();
    }

    enum Bytes implements MethodDescriptor.Marshaller<byte[]> {
        INSTANCE;

        @Override public InputStream stream(byte[] value) { return new ByteArrayInputStream(value); }

        @Override public byte[] parse(InputStream stream) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = stream.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            } catch (java.io.IOException e) {
                return EMPTY;
            }
        }
    }
}

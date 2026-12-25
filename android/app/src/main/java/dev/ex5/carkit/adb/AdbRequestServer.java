package dev.ex5.carkit.adb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The listening side of "ADB on request" (AdbRequest has the protocol): TCP port 29090 on one address (the head
 * unit's address on the Wi-Fi), and for the emulator test also 127.0.0.1. One thread accepts; each connection gets a
 * short thread of its own, at most MAX_OPEN at a time (more are closed at once). A connection lives at most
 * AdbRequest.NONCE_MS. No Android in it.
 */
public final class AdbRequestServer {
    static final int MAX_OPEN = 4;

    private final AdbRequest request;
    private final List<ServerSocket> sockets = new ArrayList<>();
    private final AtomicInteger open = new AtomicInteger();
    private String bound = "";

    public AdbRequestServer(AdbRequest request) { this.request = request; }

    /** Where it listens now ("192.168.1.23:29090"), or "" when it does not. */
    public synchronized String bound() { return bound; }

    /** Listens on address:port (and 127.0.0.1:port with loopback). Throws when the port cannot be opened. */
    public synchronized void start(InetAddress address, int port, boolean loopback) throws IOException {
        stop();
        List<InetAddress> where = new ArrayList<>();
        if (address != null) where.add(address);
        if (loopback) where.add(InetAddress.getByName("127.0.0.1"));
        StringBuilder text = new StringBuilder();
        for (InetAddress a : where) {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            try {
                s.bind(new InetSocketAddress(a, port), 8);
            } catch (IOException e) {
                try { s.close(); } catch (IOException ignored) { }
                stop();
                throw e;
            }
            sockets.add(s);
            text.append(text.length() == 0 ? "" : " and ").append(a.getHostAddress()).append(':').append(port);
            Thread t = new Thread(() -> acceptLoop(s), "carkit-adb-request");
            t.setDaemon(true);
            t.start();
        }
        bound = text.toString();
    }

    public synchronized void stop() {
        for (ServerSocket s : sockets) { try { s.close(); } catch (IOException ignored) { } }
        sockets.clear();
        bound = "";
    }

    private void acceptLoop(ServerSocket server) {
        while (!server.isClosed()) {
            final Socket c;
            try {
                c = server.accept();
            } catch (IOException e) {
                return;     // closed
            }
            if (open.incrementAndGet() > MAX_OPEN) {
                open.decrementAndGet();
                try { c.close(); } catch (IOException ignored) { }
                continue;
            }
            Thread t = new Thread(() -> {
                try { serve(c); } finally { open.decrementAndGet(); }
            }, "carkit-adb-request-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(Socket c) {
        String from = c.getInetAddress() == null ? "?" : c.getInetAddress().getHostAddress();
        try (Socket s = c) {
            s.setSoTimeout((int) AdbRequest.NONCE_MS);
            s.setTcpNoDelay(true);
            OutputStream out = s.getOutputStream();
            AdbRequest.Challenge ch = request.challenge();
            out.write((AdbRequest.helloLine(ch) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String line;
            try {
                line = readLine(s.getInputStream());
            } catch (SocketTimeoutException e) {
                request.noAnswer(from, "no answer within " + (AdbRequest.NONCE_MS / 1000) + " s");
                return;
            }
            if (line == null) {
                request.noAnswer(from, "the connection was closed without a request, or the line was too long");
                return;
            }
            String reply = request.handle(ch, line, from);
            out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException | RuntimeException e) {
            request.noAnswer(from, e.getClass().getSimpleName());
        }
    }

    /** One line up to "\n" (a "\r" before it is dropped); null at the end of the stream or past MAX_LINE bytes. */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int x = in.read();
            if (x < 0) return null;
            if (x == '\n') break;
            if (b.size() >= AdbRequest.MAX_LINE) return null;
            b.write(x);
        }
        String s = new String(b.toByteArray(), StandardCharsets.UTF_8);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }
}

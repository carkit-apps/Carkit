package dev.ex5.carkit.ha;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/**
 * One message to Home Assistant's webhook (0.13.0, Away): a POST over HTTPS and nothing else, with no Android in it. The
 * platform's own checks of the certificate and the name count, unchanged (on Android 11: the system's authorities only).
 * A redirect is not followed, the answer's body is thrown away, nothing of a connection is kept, and the address is never part of
 * a reason given back: Java's own messages hold it, so none of them is passed on.
 */
final class Webhook {
    private static final int TIMEOUT_MS = 10_000;

    private volatile HttpURLConnection current;
    private volatile boolean cancelled;

    /** Sends; null when the server took it (2xx), else why not. Takes as long as the network does: never on the bridge's thread. */
    String post(String address, String json, String version) {
        if (Away.problem(address) != null) return "the address can't be used";
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(address.trim()).openConnection();
            if (!(c instanceof HttpsURLConnection)) return "the address can't be used";
            return send(c, json, version, TIMEOUT_MS);
        } catch (IOException | RuntimeException e) {
            return why(e);
        }
    }

    String send(HttpURLConnection c, String json, String version, int timeoutMs) {
        current = c;
        try {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "Carkit/" + version);
            c.setRequestProperty("Connection", "close");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            if (cancelled) return "cancelled";
            try (OutputStream out = c.getOutputStream()) { out.write(body); }
            int code = c.getResponseCode();
            throwAway(c);           // (only once there is an answer: asked for before, it would send again)
            if (code >= 200 && code < 300) return null;
            if (code >= 300 && code < 400) return "the server answered " + code + " (go to another address), which Carkit doesn't follow";
            return code < 0 ? "the server's answer makes no sense" : "the server answered " + code;
        } catch (IOException | RuntimeException e) {
            return why(e);
        } finally {
            c.disconnect();
            current = null;
        }
    }

    /**
     * Closes the answer's body without looking at it. disconnect() alone ends the socket, but Android then still counts the
     * connection as in use and keeps it and a thread for it.
     */
    private static void throwAway(HttpURLConnection c) {
        try {
            InputStream in = c.getErrorStream();
            if (in == null) in = c.getInputStream();
            if (in != null) in.close();
        } catch (IOException | RuntimeException ignored) { }
    }

    /** Ends it from another thread. */
    void cancel() {
        cancelled = true;
        HttpURLConnection c = current;
        if (c != null) { try { c.disconnect(); } catch (RuntimeException ignored) { } }
    }

    /** The reason in plain words, by the kind of failure alone. */
    static String why(Exception e) {
        if (e instanceof UnknownHostException) return "the server's name can't be found";
        if (e instanceof SocketTimeoutException) return "no answer in time";
        if (e instanceof ConnectException || e instanceof NoRouteToHostException) return "the server can't be reached";
        if (e instanceof SSLException) {
            for (Throwable t = e; t != null; t = t.getCause()) if (t instanceof java.security.cert.CertificateException) return "the server's certificate isn't trusted";
            return e instanceof javax.net.ssl.SSLPeerUnverifiedException ? "the server's certificate isn't trusted" : "no encrypted connection to the server";
        }
        return e instanceof IOException ? "the connection broke" : "it could not be sent";
    }
}

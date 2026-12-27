package dev.ex5.carkit.ha;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.net.SocketFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Does the MQTT server offer TLS, and can Carkit use it (0.8.7)? No Android in it (HaTls runs it, in the background). On each
 * port: a connection, the TLS handshake exactly as MqttClient makes it, and the end; not one byte of MQTT, so no user name
 * and no password, whatever answers there.
 */
public final class TlsProbe {
    /** What was found. TRUSTED: use it. The others say why not. */
    public static final String TRUSTED = "trusted", OTHER_NAME = "other-name", SELF_SIGNED = "self-signed", EXPIRED = "expired", NOT_YET = "not-yet",
            UNTRUSTED = "untrusted", NO_TLS = "no-tls", NO_ANSWER = "no-answer";
    private static final List<String> BEST_FIRST = Arrays.asList(TRUSTED, OTHER_NAME, SELF_SIGNED, NOT_YET, EXPIRED, UNTRUSTED, NO_TLS, NO_ANSWER);

    public static final class Result {
        public String kind = NO_ANSWER;
        /** What was asked for. */
        public String host = "";
        public int port;
        /** The port this was found on. */
        public int foundPort;
        /** In plain words. "" when TRUSTED, except when that is not by what the user chose (own false): then why that did not fit. */
        public String why = "";
        /** OTHER_NAME: whom the certificate is for, and the first of those names that leads to the server's address ("" = none). */
        public String names = "", useName = "";
        /** SELF_SIGNED: its SHA-256 fingerprint (64 hex digits). */
        public String fingerprint = "";
        /** EXPIRED: until; NOT_YET: from (wall ms). */
        public long date;
        public String issuer = "";
        /** TRUSTED by what the user chose (a pinned certificate or an authority of their own), not by the system. */
        public boolean own;
    }

    public static final int TLS_PORT = 8883, PLAIN_PORT = 1883;

    private final SocketFactory sockets;
    private final Tls.Resolver dns;
    private final X509TrustManager system;     // null = the system's own (the desk tests give another)
    private final Tls own;                     // the certificate or authority the user chose, tried first; null = none
    private final int timeoutMs;

    TlsProbe(SocketFactory sockets, Tls.Resolver dns, int timeoutMs, Tls own, X509TrustManager system) {
        this.own = own;
        this.sockets = sockets;
        this.dns = dns;
        this.timeoutMs = timeoutMs;
        this.system = system;
    }

    /** The port given, and the standard port for TLS as well when that one is the standard plain port. The best answer of the two. */
    public Result run(String host, int port) { return run(host, port == PLAIN_PORT ? new int[] { port, TLS_PORT } : new int[] { port }); }

    Result run(String host, int[] ports) {
        Result best = null;
        for (int p : ports) {
            Result r = one(host, p);
            r.host = host;
            r.port = ports[0];
            r.foundPort = p;
            if (best == null || BEST_FIRST.indexOf(r.kind) < BEST_FIRST.indexOf(best.kind)) best = r;
            if (TRUSTED.equals(best.kind)) break;
        }
        return best;
    }

    private Result one(String host, int port) {
        Result r = new Result();
        Socket plain = null;
        InetAddress[] at;
        try {
            at = dns.all(host);
            plain = Tls.connect(sockets, dns, host, port, timeoutMs, null);
        } catch (IOException | RuntimeException e) {
            close(plain);
            r.why = MqttClient.why(e);
            return r;
        }
        String ownWhy = "";
        try {
            if (own != null) {
                try {
                    own.open(plain, host, port, timeoutMs).close();
                    r.kind = TRUSTED;
                    r.own = true;
                    return r;
                } catch (Tls.Refused e) {
                    close(plain);
                    ownWhy = e.getMessage();
                    if (e.chain == null) { r.kind = NO_TLS; r.why = ownWhy; return r; }
                    plain = Tls.connect(sockets, dns, host, port, timeoutMs, null);
                }
            }
            Tls.system(system).open(plain, host, port, timeoutMs).close();
            r.kind = TRUSTED;
            r.why = ownWhy;
        } catch (Tls.Refused e) {
            r.kind = classify(e, host, r, at);
            // Android looks at the name before the signer and then says only that the name is wrong
            r.why = !ownWhy.isEmpty() ? ownWhy : UNTRUSTED.equals(r.kind) ? Tls.unknownSigner(e.chain[0]) : e.getMessage();
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            r.why = MqttClient.why(e);
        } finally {
            close(plain);
        }
        return r;
    }

    private String classify(Tls.Refused e, String host, Result r, InetAddress[] at) {
        if (e.chain == null || e.chain.length == 0) return NO_TLS;
        X509Certificate leaf = e.chain[0];
        long now = System.currentTimeMillis();
        r.issuer = Tls.issuer(leaf);
        r.names = Tls.forWhom(leaf);
        if (Tls.selfSigned(leaf)) { r.fingerprint = Tls.fingerprint(leaf); return SELF_SIGNED; }
        if (now > leaf.getNotAfter().getTime()) { r.date = leaf.getNotAfter().getTime(); return EXPIRED; }
        if (now < leaf.getNotBefore().getTime()) { r.date = leaf.getNotBefore().getTime(); return NOT_YET; }
        // the chain alone, without the name: is it the name only?
        try {
            if (!e.trusted(system)) return UNTRUSTED;
        } catch (GeneralSecurityException x) { return UNTRUSTED; }
        r.useName = usable(leaf, host, at);
        return OTHER_NAME;
    }

    /** The first name of the certificate that leads to the same address as the one entered; "" when none does (or it names only "*.…"). */
    private String usable(X509Certificate leaf, String host, InetAddress[] at) {
        Set<InetAddress> here = new HashSet<>(Arrays.asList(at));
        for (String n : Tls.names(leaf, 2)) {
            if (n.startsWith("*") || n.equalsIgnoreCase(host)) continue;
            try {
                for (InetAddress a : dns.all(n)) if (here.contains(a)) return n;
            } catch (IOException | RuntimeException ignored) { }
        }
        return "";
    }

    private static void close(Socket s) { if (s != null) { try { s.close(); } catch (IOException ignored) { } } }

    static String day(long ms) { return Tls.day(new Date(ms)); }
}

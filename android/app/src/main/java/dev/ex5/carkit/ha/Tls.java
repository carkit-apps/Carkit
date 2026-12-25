package dev.ex5.carkit.ha;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.SocketFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * TLS to the MQTT server (0.8.7), with no Android in it: which certificate is accepted, and why one is not. Used by the
 * connection (MqttClient) and by the test for TLS (TlsProbe), so that what the test finds is what the connection does.
 *
 * Three ways to trust, in this order:
 *   - pin: exactly the one certificate whose SHA-256 fingerprint is given (a self-signed server the owner accepted). Neither its
 *     name nor its dates are looked at: it is that very certificate or it is not;
 *   - ca: only the certificate(s) in the PEM text given (a private authority);
 *   - else the system's own list. A public certificate that is renewed (every 60 to 90 days with Let's Encrypt) goes on working,
 *     as nothing of it is remembered.
 * Except with a pin the certificate must be made out to the host connected to: the platform's own check, asked for with
 * setEndpointIdentificationAlgorithm("HTTPS"), which Android 11 and Java both do inside the handshake (an IP address counts only
 * when the certificate names it). The name asked for goes to the server (SNI), unless it is an IP address.
 */
public final class Tls {
    /** Passes everything on to the trust chosen, and keeps the chain the server showed, to say why it failed. */
    private static final class Seen extends X509ExtendedTrustManager {
        final X509TrustManager to;
        volatile X509Certificate[] chain;
        volatile String type = "";
        Seen(X509TrustManager to) { this.to = to; }
        @Override public void checkServerTrusted(X509Certificate[] c, String type, Socket s) throws CertificateException {
            chain = c;
            this.type = type;
            if (to instanceof X509ExtendedTrustManager) ((X509ExtendedTrustManager) to).checkServerTrusted(c, type, s);
            else to.checkServerTrusted(c, type);
        }
        @Override public void checkServerTrusted(X509Certificate[] c, String type, SSLEngine e) throws CertificateException { throw new CertificateException("not used"); }
        @Override public void checkServerTrusted(X509Certificate[] c, String type) throws CertificateException { chain = c; to.checkServerTrusted(c, type); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t, Socket s) throws CertificateException { throw new CertificateException("not used"); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t, SSLEngine e) throws CertificateException { throw new CertificateException("not used"); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t) throws CertificateException { throw new CertificateException("not used"); }
        @Override public X509Certificate[] getAcceptedIssuers() { return to.getAcceptedIssuers(); }
    }

    /** Only the one certificate with this fingerprint. */
    private static final class Pin extends X509ExtendedTrustManager {
        final String sha256;
        Pin(String sha256) { this.sha256 = sha256; }
        private void check(X509Certificate[] c) throws CertificateException {
            if (c == null || c.length == 0 || !sha256.equalsIgnoreCase(fingerprint(c[0]))) throw new CertificateException("not the certificate that was accepted");
        }
        @Override public void checkServerTrusted(X509Certificate[] c, String t, Socket s) throws CertificateException { check(c); }
        @Override public void checkServerTrusted(X509Certificate[] c, String t, SSLEngine e) throws CertificateException { check(c); }
        @Override public void checkServerTrusted(X509Certificate[] c, String t) throws CertificateException { check(c); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t, Socket s) throws CertificateException { throw new CertificateException("not used"); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t, SSLEngine e) throws CertificateException { throw new CertificateException("not used"); }
        @Override public void checkClientTrusted(X509Certificate[] c, String t) throws CertificateException { throw new CertificateException("not used"); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    private final Seen trust;
    private final SSLContext context;
    private final boolean pinned;

    private Tls(X509TrustManager t, boolean pinned) throws GeneralSecurityException {
        this.trust = new Seen(t);
        this.pinned = pinned;
        this.context = SSLContext.getInstance("TLS");
        this.context.init(null, new TrustManager[] { trust }, null);
    }

    /** By the settings: a pin, else the authority's certificate(s) in PEM, else the system's list. */
    public static Tls of(String pinSha256, String caPem) throws GeneralSecurityException, IOException {
        if (pinSha256 != null && !pinSha256.trim().isEmpty()) return new Tls(new Pin(pinSha256.trim()), true);
        if (caPem != null && !caPem.trim().isEmpty()) return new Tls(authority(caPem), false);
        return system(null);
    }

    /** The system's list of authorities; in the desk tests, another one. */
    static Tls system(X509TrustManager instead) throws GeneralSecurityException {
        return new Tls(instead != null ? instead : manager(null), false);
    }

    private static X509TrustManager authority(String pem) throws GeneralSecurityException, IOException {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        Collection<? extends Certificate> certs = cf.generateCertificates(new ByteArrayInputStream(pem.trim().getBytes(StandardCharsets.US_ASCII)));
        if (certs.isEmpty()) throw new CertificateException("no certificate in the text given");
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        int i = 0;
        for (Certificate c : certs) ks.setCertificateEntry("ca" + (i++), c);
        return manager(ks);
    }

    static X509TrustManager manager(KeyStore ks) throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        for (TrustManager t : tmf.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new GeneralSecurityException("no certificate check on this system");
    }

    /** TLS over a connected socket: the handshake, with the certificate and its name checked. Throws with a plain reason (Refused). */
    public SSLSocket open(Socket plain, String host, int port, int timeoutMs) throws IOException {
        SSLSocket s = (SSLSocket) context.getSocketFactory().createSocket(plain, host, port, true);
        try {
            s.setSoTimeout(timeoutMs);
            SSLParameters p = s.getSSLParameters();
            if (!pinned) p.setEndpointIdentificationAlgorithm("HTTPS");
            if (!isIp(host)) {
                try { p.setServerNames(Collections.singletonList(new SNIHostName(host))); } catch (IllegalArgumentException ignored) { }   // not a name SNI can carry
            }
            s.setSSLParameters(p);
            trust.chain = null;
            s.startHandshake();
            return s;
        } catch (IOException | RuntimeException e) {
            X509Certificate[] c = trust.chain;
            try { s.close(); } catch (IOException ignored) { }
            throw new Refused(why(e, c, host, pinned, System.currentTimeMillis()), e, c, trust.type);
        }
    }

    /** A handshake that failed: the reason in plain words, and what the server showed (null = no certificate at all). */
    public static final class Refused extends IOException {
        final X509Certificate[] chain;
        final String type;
        Refused(String why, Throwable cause, X509Certificate[] chain, String type) { super(why, cause); this.chain = chain; this.type = type; }

        /** The chain alone, without the name: does the system trust it? */
        boolean trusted(X509TrustManager system) throws GeneralSecurityException {
            try {
                (system != null ? system : manager(null)).checkServerTrusted(chain, type.isEmpty() ? "UNKNOWN" : type);
                return true;
            } catch (CertificateException e) { return false; }
        }
    }

    /** A connection to host, over sockets, the name looked up by dns: IPv4 first (the server is at home), each address in turn. */
    static Socket connect(SocketFactory sockets, Resolver dns, String host, int port, int timeoutMs, Watch watch) throws IOException {
        List<InetAddress> at = new ArrayList<>(), v6 = new ArrayList<>();
        for (InetAddress a : dns.all(host)) (a instanceof java.net.Inet4Address ? at : v6).add(a);
        at.addAll(v6);
        IOException last = null;
        for (InetAddress a : at) {
            Socket s = sockets.createSocket();
            try {
                if (watch != null) watch.trying(s);
                s.connect(new InetSocketAddress(a, port), timeoutMs);
                return s;
            } catch (IOException e) {
                last = e;
                try { s.close(); } catch (IOException ignored) { }
            }
        }
        throw last != null ? last : new java.net.UnknownHostException(host);
    }

    /** Told of each socket before it connects, so that it can be closed from another thread. */
    interface Watch { void trying(Socket s) throws IOException; }

    // ------------------------------------------------------------------ why not

    static String why(Throwable e, X509Certificate[] chain, String host, boolean pinned, long now) {
        if (chain == null || chain.length == 0) {
            String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("alert")) return "the server and the car did not agree on TLS (is the server's TLS too old?)";
            if (e instanceof java.net.SocketTimeoutException) return "the server did not answer in an encrypted way";
            return "the server offers no TLS on this port";
        }
        X509Certificate leaf = chain[0];
        if (pinned) return "the server shows another certificate than the one you trusted";
        if (now > leaf.getNotAfter().getTime()) return "the server's certificate expired on " + day(leaf.getNotAfter()) + " (the car's clock says " + day(new Date(now)) + ")";
        if (now < leaf.getNotBefore().getTime()) return "the server's certificate is valid only from " + day(leaf.getNotBefore()) + ", but the car's clock says " + day(new Date(now)) + ": is the clock right?";
        if (selfSigned(leaf)) return "the server shows a certificate it made itself";     // before the name: Android looks at the name first
        if (untrusted(e)) return unknownSigner(leaf);
        if (!matches(leaf, host)) return "the server's certificate is for " + forWhom(leaf) + ", not for " + host;
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    static String unknownSigner(X509Certificate leaf) { return "the car does not know who signed the server's certificate (\"" + issuer(leaf) + "\")"; }

    /** The chain itself was not accepted (rather than the name): neither Java nor Android gives that a class of its own for both. */
    private static boolean untrusted(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.security.cert.CertPathValidatorException || t instanceof java.security.cert.CertPathBuilderException) return true;
            if (t == t.getCause()) break;
        }
        return false;
    }

    /** For the explanations and the test only: the platform decides whether a connection may go on. */
    static boolean matches(X509Certificate c, String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (isIp(h)) return names(c, 7).contains(h);
        for (String n : names(c, 2)) {
            if (n.equals(h)) return true;
            int dot = h.indexOf('.');
            if (n.startsWith("*.") && dot > 0 && h.substring(dot).equals(n.substring(1))) return true;
        }
        return false;
    }

    /** The names a certificate is made out to: type 2 = host names, 7 = IP addresses. */
    static List<String> names(X509Certificate c, int type) {
        List<String> out = new ArrayList<>();
        try {
            Collection<List<?>> all = c.getSubjectAlternativeNames();
            if (all != null) for (List<?> n : all) if (Integer.valueOf(type).equals(n.get(0)) && n.get(1) instanceof String) out.add(((String) n.get(1)).toLowerCase(Locale.ROOT));
        } catch (CertificateParsingException ignored) { }
        return out;
    }

    static String forWhom(X509Certificate c) {
        List<String> n = names(c, 2);
        n.addAll(names(c, 7));
        if (n.isEmpty()) return "no name at all";
        return n.size() <= 3 ? String.join(", ", n) : String.join(", ", n.subList(0, 3)) + " and " + (n.size() - 3) + " more";
    }

    static String issuer(X509Certificate c) {
        String dn = c.getIssuerX500Principal().getName();
        for (String key : new String[] { "CN=", "O=" }) {
            int i = dn.indexOf(key);
            if (i < 0) continue;
            int e = dn.indexOf(',', i);
            return dn.substring(i + key.length(), e < 0 ? dn.length() : e);
        }
        return dn;
    }

    static boolean selfSigned(X509Certificate c) {
        if (!c.getSubjectX500Principal().equals(c.getIssuerX500Principal())) return false;
        try { c.verify(c.getPublicKey()); return true; } catch (GeneralSecurityException e) { return false; }
    }

    /** SHA-256 over the certificate, as 64 hex digits. */
    static String fingerprint(X509Certificate c) {
        try {
            StringBuilder b = new StringBuilder(64);
            for (byte x : MessageDigest.getInstance("SHA-256").digest(c.getEncoded())) b.append(String.format(Locale.ROOT, "%02X", x));
            return b.toString();
        } catch (GeneralSecurityException e) { return ""; }
    }

    /** "AB:CD:…", as openssl shows it. */
    public static String colons(String hex) { return hex.replaceAll("(..)(?=.)", "$1:"); }

    static boolean isIp(String host) { return host.matches("\\d{1,3}(\\.\\d{1,3}){3}") || host.indexOf(':') >= 0; }

    static String day(Date d) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM yyyy", Locale.ROOT);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(d);
    }

    /** Names to addresses (on Android: over the home Wi-Fi). */
    public interface Resolver { InetAddress[] all(String name) throws IOException; }
}

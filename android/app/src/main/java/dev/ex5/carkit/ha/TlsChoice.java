package dev.ex5.carkit.ha;

/**
 * What Carkit makes of the test for TLS (TlsProbe), with no Android in it (0.8.7): switch over by itself or not, what to offer,
 * and what the screen says. Switched over by itself only for a certificate the car trusts for the very address entered. Never
 * back: once encrypted, a server that no longer encrypts gives an error, not a plain connection.
 */
public final class TlsChoice {
    private TlsChoice() {}

    public static final String USE_NAME = "use-name", TRUST = "trust";

    /** The settings that matter here. */
    public static final class Now {
        public String host = "";
        public int port;
        public boolean tls;
        /** Carkit switched it on by itself. */
        public boolean bySelf;
        /** Switched off by the user since the server was last saved: then Carkit leaves it off. */
        public boolean offByHand;
        /** The fingerprint the user trusted, or an authority's own certificate file. */
        public boolean pinned, ownCa;
        public boolean testing;
        /** The last result for this server and port; null = none. */
        public TlsProbe.Result last;
    }

    /**
     * Switch to TLS (or, with it on, to the port it was found on). A certificate or authority the user chose is given up for
     * the system's list only when they just saved another server (saved), never because the connection stopped working.
     */
    public static boolean switchOver(Now n, TlsProbe.Result r, boolean saved) {
        if (!TlsProbe.TRUSTED.equals(r.kind)) return false;
        if (notChosen(n, r)) return saved;
        return n.tls ? n.port != r.foundPort : !n.offByHand;
    }

    /** Trusted by the system, but not what the user chose to trust. */
    private static boolean notChosen(Now n, TlsProbe.Result r) { return n.tls && (n.pinned || n.ownCa) && !r.own; }

    private static boolean works(Now n) { return TlsProbe.TRUSTED.equals(n.last.kind) && !notChosen(n, n.last); }

    /** What the user can do about it: USE_NAME, TRUST, or "". */
    public static String offer(Now n) {
        TlsProbe.Result r = n.last;
        if (r == null || n.testing || (n.offByHand && !n.tls)) return "";
        if (TlsProbe.OTHER_NAME.equals(r.kind) && !r.useName.isEmpty()) return USE_NAME;
        return TlsProbe.SELF_SIGNED.equals(r.kind) ? TRUST : "";
    }

    /** A result that says why it is not (or no longer) encrypted: testing again can help. */
    public static boolean problem(Now n) { return n.last != null && !n.testing && !works(n) && !(n.offByHand && !n.tls); }

    /** The line under "Encrypted connection (TLS)". */
    public static String line(Now n) {
        if (n.host.isEmpty()) return "Tested by itself once the server is filled in and saved";
        if (n.testing) return "Testing whether your server can encrypt the connection…";
        TlsProbe.Result r = n.last;
        if (n.tls) {
            if (r != null && !works(n) && !TlsProbe.NO_ANSWER.equals(r.kind)) return "On, but it doesn't work: " + r.why;
            return n.pinned ? "On · only with the certificate you trusted" : n.ownCa ? "On · the server's certificate is checked with your own certificate file"
                    : n.bySelf ? "On · Carkit switched it on, because your server offers it. The server's certificate and name are checked at every connection"
                    : "On · the server's certificate and its name are checked at every connection";
        }
        if (n.offByHand) return "Not encrypted: you turned this off";
        if (r == null) return "Not encrypted. Tested the next time the car is on your home Wi-Fi";
        switch (r.kind) {
            case TlsProbe.TRUSTED: return "Your server can encrypt the connection: switching over…";
            case TlsProbe.NO_TLS: return r.why.contains("offers no TLS") || r.why.contains("in an encrypted way") ? "Not encrypted: your server offers no TLS" : "Not encrypted: " + r.why;
            case TlsProbe.OTHER_NAME: return r.useName.isEmpty()
                    ? "Not encrypted: your server's certificate is for " + r.names + ", and from the car that name doesn't lead to " + r.host
                    : "Not encrypted yet: your server's certificate is for " + r.useName + ", not for " + r.host;
            case TlsProbe.SELF_SIGNED: return "Not encrypted yet: your server made its own certificate, so only you can tell whether it is the right one";
            case TlsProbe.NO_ANSWER: return "Not encrypted. Not tested: " + r.why;
            default: return "Not encrypted: " + r.why;
        }
    }
}

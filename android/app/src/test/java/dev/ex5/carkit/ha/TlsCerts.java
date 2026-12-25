package dev.ex5.carkit.ha;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;

/** For the TLS desk tests: certificates made with the keytool of the Java that runs the tests, and a server on 127.0.0.1 that shows one. */
final class TlsCerts {
    static final char[] PASS = "password".toCharArray();
    private static File store;

    /** Once per run: an authority the "system" trusts, one it does not, and server certificates of every kind. */
    static synchronized File store() throws Exception {
        if (store != null) return store;
        File dir = Files.createTempDirectory("carkit-tls").toFile();
        File f = new File(dir, "certs.p12");
        make(f, "ca", null, "CN=Test Authority,O=Test", null, "-1d", 3650, "-ext", "bc:c");
        make(f, "foreign", null, "CN=Unknown Authority", null, "-1d", 3650, "-ext", "bc:c");
        make(f, "name", "ca", "CN=broker.example", "dns:broker.example,dns:second.example", "-1d", 90);
        make(f, "renewed", "ca", "CN=broker.example", "dns:broker.example", "-1d", 90);
        make(f, "address", "ca", "CN=broker.example", "dns:broker.example,ip:192.168.7.5", "-1d", 90);
        make(f, "wild", "ca", "CN=home.example", "dns:*.home.example", "-1d", 90);
        make(f, "expired", "ca", "CN=broker.example", "dns:broker.example", "-100d", 90);
        make(f, "early", "ca", "CN=broker.example", "dns:broker.example", "+10d", 90);
        make(f, "stranger", "foreign", "CN=broker.example", "dns:broker.example", "-1d", 90);
        make(f, "self", null, "CN=mosquitto", null, "-1d", 3650);
        make(f, "self2", null, "CN=mosquitto", null, "-1d", 3650);
        for (File x : new File[] { f, dir }) x.deleteOnExit();
        store = f;
        return f;
    }

    private static void make(File f, String alias, String signer, String dn, String san, String from, int days, String... more) throws Exception {
        List<String> c = new ArrayList<>(Arrays.asList(new File(System.getProperty("java.home"), "bin/keytool").getPath(), "-genkeypair", "-alias", alias,
                "-keyalg", "EC", "-groupname", "secp256r1", "-dname", dn, "-startdate", from, "-validity", String.valueOf(days),
                "-storetype", "PKCS12", "-keystore", f.getPath(), "-storepass", new String(PASS)));
        if (signer != null) c.addAll(Arrays.asList("-signer", signer));
        if (san != null) c.addAll(Arrays.asList("-ext", "san=" + san));
        c.addAll(Arrays.asList(more));
        Process p = new ProcessBuilder(c).redirectErrorStream(true).start();
        p.getOutputStream().close();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = p.getInputStream().read(b)) > 0; ) out.write(b, 0, n);
        if (p.waitFor() != 0) throw new IOException("keytool: " + out);
    }

    private static KeyStore load() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(store())) { ks.load(in, PASS); }
        return ks;
    }

    static X509Certificate cert(String alias) throws Exception { return (X509Certificate) load().getCertificate(alias); }

    /** The pretend system list: the test authority alone. */
    static X509TrustManager system() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setCertificateEntry("ca", cert("ca"));
        return Tls.manager(ks);
    }

    static String pem(String alias) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n" + java.util.Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(cert(alias).getEncoded()) + "\n-----END CERTIFICATE-----\n";
    }

    /** Every name leads to 127.0.0.1, except those given, which lead elsewhere. */
    static Tls.Resolver dns(String... elsewhere) {
        return name -> new InetAddress[] { InetAddress.getByAddress(name, Arrays.asList(elsewhere).contains(name) ? new byte[] { 10, 9, 8, 7 } : new byte[] { 127, 0, 0, 1 }) };
    }

    /** What the server does with a connection. */
    enum Kind { TLS, CLOSES, SILENT }

    /** A server on 127.0.0.1. TLS with the given certificate: everything after the handshake is kept, and an MQTT CONNECT is accepted. */
    static final class Server implements AutoCloseable {
        final ServerSocket listening = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        final int port = listening.getLocalPort();
        final java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
        final List<String> asked = new ArrayList<>();      // the names asked for (SNI), "" = none
        private final Kind kind;
        private volatile SSLContext context;

        Server(Kind kind, String alias) throws Exception {
            this.kind = kind;
            if (kind == Kind.TLS) show(alias);
            Thread t = new Thread(() -> {
                while (true) {
                    try {
                        Socket s = listening.accept();
                        Thread one = new Thread(() -> serve(s));
                        one.setDaemon(true);
                        one.start();
                    } catch (IOException e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        /** The certificate shown from now on (a renewal). */
        void show(String alias) throws Exception {
            KeyStore all = load(), ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setKeyEntry("server", all.getKey(alias, PASS), PASS, all.getCertificateChain(alias));
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, PASS);
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(kmf.getKeyManagers(), null, null);
            context = c;
        }

        synchronized byte[] bytes() { return got.toByteArray(); }

        private void serve(Socket plain) {
            try (Socket p = plain) {
                p.setSoTimeout(5_000);
                Socket s = p;
                if (kind == Kind.CLOSES) { keep(p.getInputStream().read()); return; }
                if (kind == Kind.TLS) {
                    SSLSocket t = (SSLSocket) context.getSocketFactory().createSocket(p, null, p.getPort(), true);
                    t.setUseClientMode(false);
                    t.startHandshake();
                    StringBuilder names = new StringBuilder();
                    for (SNIServerName n : ((ExtendedSSLSession) t.getSession()).getRequestedServerNames()) names.append(new String(n.getEncoded(), "US-ASCII"));
                    synchronized (this) { asked.add(names.toString()); }
                    s = t;
                }
                boolean first = true;
                byte[] b = new byte[4096];
                for (int n; (n = s.getInputStream().read(b)) > 0; ) {
                    synchronized (this) { got.write(b, 0, n); }
                    if (kind == Kind.TLS && first) { s.getOutputStream().write(new byte[] { 0x20, 2, 0, 0 }); s.getOutputStream().flush(); }
                    first = false;
                }
            } catch (IOException ignored) { }
        }

        private synchronized void keep(int b) { if (b >= 0) got.write(b); }

        @Override public void close() throws IOException { listening.close(); }
    }
}

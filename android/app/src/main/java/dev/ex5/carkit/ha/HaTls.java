package dev.ex5.carkit.ha;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Handler;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiNow;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * The test for TLS inside the main process (0.8.7): when the server or the port was saved, once after the update to 0.8.7, when
 * the user asks, and when an encrypted connection stopped working (to say why). Only on the home Wi-Fi, over that network, in
 * a thread of its own that ends with the test; not at home: it waits for the next connection there. What it finds goes into the
 * settings (TlsChoice decides); the bridge then connects anew.
 */
final class HaTls {
    private static final int TIMEOUT_MS = 6_000;

    private final Context context;
    private final Handler handler;
    private final HaSettings settings;
    /** The settings changed: the bridge must have them. */
    private final Runnable changed;
    private boolean testing, again;
    private boolean saved;              // the server was saved and not tested since
    private String explained = "";      // the bridge's reason that was looked into last

    HaTls(Context context, Handler handler, HaSettings settings, Runnable changed) {
        this.context = context;
        this.handler = handler;
        this.settings = settings;
        this.changed = changed;
    }

    boolean testing() { return testing; }

    /** The server or the port was saved. */
    void onSaved() {
        settings.setTlsTested(false);
        settings.setTlsOffByHand(false);
        settings.forgetTls();
        saved = true;
        // the bridge gets the new server after the test, so that a server that encrypts never sees the password in the open
        if (!test("the server was saved")) changed.run();
    }

    /** The bridge says how its connection is. */
    void onBridge(String state, String error) {
        if ("connected".equals(state)) {
            explained = "";
            if (settings.tls() && TlsChoice.problem(settings.tlsNow(false))) settings.forgetTls();      // it works again
            if (!settings.tlsTested()) {
                if (settings.tls()) settings.setTlsTested(true);        // it works encrypted already
                else test("not tested yet");
            }
        } else if ("waiting".equals(state)) {
            if (settings.tls() && error.startsWith(MqttClient.TLS_WHY)) {
                if (error.equals(explained)) return;
                explained = error;
                test("the encrypted connection doesn't work");
            } else if (!settings.tlsTested()) test("not tested yet");
        }
    }

    /** False when it cannot be tested now. */
    boolean test(String why) {
        final String host = settings.host();
        final int port = settings.port();
        if (host.isEmpty()) return false;
        if (testing) { again = true; return true; }
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        HomeCheck.Result home = HomeCheck.check(new WifiSettings(context).homeRules(), WifiNow.read(wifi, cm));
        final Network net = WifiNow.wifiNetwork(cm);
        if (!home.home() || net == null) {
            log("test for TLS (" + why + "): not now, " + home.text + "; at the next connection at home");
            settings.setTlsTested(false);
            return false;
        }
        testing = true;
        final String pin = settings.pin(), ca = settings.ca();
        log("test for TLS (" + why + "): " + host + ", port " + port + (port == TlsProbe.PLAIN_PORT ? " and " + TlsProbe.TLS_PORT : "") + "; no user name or password is sent");
        Thread t = new Thread(() -> {
            TlsProbe.Result r;
            try {
                Tls own = pin.isEmpty() && ca.isEmpty() ? null : Tls.of(pin, ca);
                r = new TlsProbe(net.getSocketFactory(), net::getAllByName, TIMEOUT_MS, own, null).run(host, port);
            } catch (Exception e) {
                r = new TlsProbe.Result();
                r.host = host;
                r.port = port;
                r.why = MqttClient.why(e);
            }
            final TlsProbe.Result found = r;
            handler.post(() -> done(found));
        }, "carkit-ha-tls");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private void done(TlsProbe.Result r) {
        testing = false;
        if (!r.host.equals(settings.host()) || r.port != settings.port() || again) {
            again = false;
            if (!test("the server changed meanwhile")) changed.run();
            return;
        }
        log("test for TLS: " + r.kind + " on port " + r.foundPort + (r.why.isEmpty() ? "" : ": " + r.why)
                + (r.useName.isEmpty() ? "" : "; " + r.useName + " leads to the same address") + (r.fingerprint.isEmpty() ? "" : "; SHA-256 " + Tls.colons(r.fingerprint)));
        boolean answered = !TlsProbe.NO_ANSWER.equals(r.kind), wasSaved = saved;
        settings.setTlsTested(answered);
        if (answered) saved = false;
        if (TlsChoice.switchOver(settings.tlsNow(false), r, wasSaved)) {
            log("the server encrypts and its certificate is trusted for " + r.host + ": switched to the encrypted connection, port " + r.foundPort);
            boolean bySelf = !settings.tls() || settings.tlsNow(false).bySelf;
            settings.useTls(r.host, r.foundPort, r.own ? settings.pin() : "", r.own ? settings.ca() : "");
            if (bySelf) settings.setTlsBySelf();
            r.port = r.foundPort;
            settings.saveTls(r);
            changed.run();
            return;
        }
        settings.saveTls(r);
        changed.run();
    }

    /** "Use <name>": the server's own name in place of the address, and encrypted. */
    void useName() {
        TlsProbe.Result r = settings.tlsNow(false).last;
        if (r == null || !TlsProbe.OTHER_NAME.equals(r.kind) || r.useName.isEmpty()) return;
        log("the server's name is used from now on: " + r.useName + " in place of " + r.host + ", encrypted, port " + r.foundPort);
        settings.useTls(r.useName, r.foundPort, "", "");
        settings.setTlsOffByHand(false);
        changed.run();
        test("the server's name was chosen");
    }

    /** "Trust it": exactly this certificate from now on. */
    void trust() {
        TlsProbe.Result r = settings.tlsNow(false).last;
        if (r == null || !TlsProbe.SELF_SIGNED.equals(r.kind) || r.fingerprint.isEmpty()) return;
        log("the server's own certificate is trusted from now on, and no other: SHA-256 " + Tls.colons(r.fingerprint) + ", port " + r.foundPort);
        settings.useTls(r.host, r.foundPort, r.fingerprint, "");
        settings.setTlsOffByHand(false);
        changed.run();
        test("the certificate was trusted");
    }

    private static void log(String line) { AppLog.write("ha", line); }
}

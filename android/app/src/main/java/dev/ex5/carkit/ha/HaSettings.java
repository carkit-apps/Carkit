package dev.ex5.carkit.ha;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The Home Assistant bridge's settings, in the app's private storage (shared_prefs/ha.xml; the app has
 * allowBackup="false"). Read and written in the main process only (the card, the ADB debug receiver); the bridge's
 * process gets them over the binding. The password and the webhook's address are never logged and never shown back.
 */
public final class HaSettings {
    public static final String PREFIX_DEFAULT = "carkit/ex5", DISCOVERY_DEFAULT = "homeassistant";
    public static final int PORT_DEFAULT = 1883, PORT_TLS = 8883;
    /** A CA certificate longer than this is not taken (a PEM certificate is a few kB). */
    public static final int CA_MAX = 64 * 1024;

    private final SharedPreferences prefs;

    public HaSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("ha", Context.MODE_PRIVATE);
    }

    public boolean enabled() { return prefs.getBoolean("enabled", false); }
    public String host() { return prefs.getString("host", ""); }
    public int port() { return prefs.getInt("port", PORT_DEFAULT); }
    public boolean tls() { return prefs.getBoolean("tls", false); }
    public String ca() { return prefs.getString("ca", ""); }
    /** 0.8.7: the SHA-256 fingerprint of the one certificate the user trusted (a self-signed server); "" = none. */
    public String pin() { return prefs.getString("pin", ""); }
    public String user() { return prefs.getString("user", ""); }
    /** Only for the connection; never shown, never logged. */
    public String password() { return prefs.getString("password", ""); }
    public boolean hasPassword() { return !password().isEmpty(); }
    /** 0.13.0: "Also away from home" (off unless switched on). */
    public boolean away() { return prefs.getBoolean("away", false); }
    /** The webhook's address, a secret like the password: only for sending; never shown, never logged. */
    public String awayUrl() { return prefs.getString("awayUrl", ""); }
    public boolean hasAwayUrl() { return !awayUrl().isEmpty(); }
    public void setAway(boolean on) { prefs.edit().putBoolean("away", on).commit(); }
    /** null when saved ("" removes it), else what is wrong with it (Away.NOT_HTTPS, Away.NOT_AN_ADDRESS); nothing is stored then. */
    public String setAwayUrl(String url) {
        String t = url == null ? "" : url.trim();
        String wrong = t.isEmpty() ? null : Away.problem(t);
        if (wrong == null) prefs.edit().putString("awayUrl", t).commit();
        return wrong;
    }
    public static boolean notHttps(String wrong) { return Away.NOT_HTTPS.equals(wrong); }
    public String prefix() { return prefs.getString("prefix", PREFIX_DEFAULT); }
    public String discovery() { return prefs.getString("discovery", DISCOVERY_DEFAULT); }
    /** 0.5.1: the device's name in Home Assistant; by default the car's own model name (ro.product.model: "Geely EX5"). */
    public String deviceName() {
        String n = prefs.getString("deviceName", "").trim();
        return n.isEmpty() ? defaultDeviceName() : n;
    }
    public static String defaultDeviceName() {
        String m = android.os.Build.MODEL;
        return m == null || m.trim().isEmpty() || m.trim().length() > NAME_MAX ? "Geely EX5" : m.trim();
    }
    public static final int NAME_MAX = 64;
    /** "" goes back to the car's model name. false when too long. */
    public boolean setDeviceName(String n) {
        String t = n == null ? "" : n.trim();
        if (t.length() > NAME_MAX) return false;
        prefs.edit().putString("deviceName", t.equals(defaultDeviceName()) ? "" : t).commit();
        return true;
    }

    /** How the last switch-off ended: "" (not yet), "cleaned", or why not. */
    public String lastStop() { return prefs.getString("lastStop", ""); }

    public void setEnabled(boolean on) { prefs.edit().putBoolean("enabled", on).commit(); }
    public void setHost(String h) { prefs.edit().putString("host", h == null ? "" : h.trim()).commit(); }
    public boolean setPort(int p) {
        if (p < 1 || p > 65535) return false;
        prefs.edit().putInt("port", p).commit();
        return true;
    }
    /** TLS on or off; the port follows when it was the other one's standard port (1883 / 8883). */
    public void setTls(boolean on) {
        SharedPreferences.Editor e = prefs.edit().putBoolean("tls", on).putBoolean("tlsBySelf", false);
        if (on && port() == PORT_DEFAULT) e.putInt("port", PORT_TLS);
        if (!on && port() == PORT_TLS) e.putInt("port", PORT_DEFAULT);
        e.commit();
    }
    public boolean setCa(String pem) {
        String t = pem == null ? "" : pem.trim();
        if (t.length() > CA_MAX) return false;
        prefs.edit().putString("ca", t).commit();
        return true;
    }
    public void setPin(String sha256) { prefs.edit().putString("pin", sha256 == null ? "" : sha256.trim()).commit(); }

    // ---- 0.8.7: the test for TLS (HaTls), and what it found for this server and port

    /** Tested for this server (or nothing to test); false: at the next connection at home. */
    boolean tlsTested() { return prefs.getBoolean("tlsTested", false); }
    public void setTlsTested(boolean t) { if (tlsTested() != t) prefs.edit().putBoolean("tlsTested", t).commit(); }
    /** The user switched TLS off after the server was saved: Carkit then doesn't switch it on by itself. */
    public void setTlsOffByHand(boolean off) { prefs.edit().putBoolean("tlsOffByHand", off).commit(); }

    void forgetTls() { prefs.edit().remove("tlsKind").commit(); }

    void saveTls(TlsProbe.Result r) {
        prefs.edit().putString("tlsKind", r.kind).putString("tlsHost", r.host).putInt("tlsPort", r.port).putInt("tlsFoundPort", r.foundPort)
                .putString("tlsWhy", r.why).putString("tlsNames", r.names).putString("tlsUseName", r.useName).putString("tlsFingerprint", r.fingerprint)
                .putBoolean("tlsOwn", r.own).commit();
    }

    /** Encrypted, with this server, port and trust, all at once. */
    void useTls(String host, int port, String pin, String ca) {
        prefs.edit().putBoolean("tls", true).putString("host", host).putInt("port", port).putString("pin", pin).putString("ca", ca).putBoolean("tlsBySelf", false).commit();
    }

    /** Carkit switched to the encrypted connection by itself (the page says so); any choice of the user ends that. */
    void setTlsBySelf() { prefs.edit().putBoolean("tlsBySelf", true).commit(); }

    /** All that TlsChoice needs; a result for another server or port does not count. */
    public TlsChoice.Now tlsNow(boolean testing) {
        TlsChoice.Now n = new TlsChoice.Now();
        n.host = host();
        n.port = port();
        n.tls = tls();
        n.bySelf = prefs.getBoolean("tlsBySelf", false);
        n.offByHand = prefs.getBoolean("tlsOffByHand", false);
        n.pinned = !pin().isEmpty();
        n.ownCa = !ca().isEmpty();
        n.testing = testing;
        String kind = prefs.getString("tlsKind", "");
        if (!kind.isEmpty() && n.host.equals(prefs.getString("tlsHost", "")) && (n.port == prefs.getInt("tlsPort", 0) || n.port == prefs.getInt("tlsFoundPort", 0))) {
            TlsProbe.Result r = new TlsProbe.Result();
            r.kind = kind;
            r.host = n.host;
            r.port = prefs.getInt("tlsPort", 0);
            r.foundPort = prefs.getInt("tlsFoundPort", 0);
            r.why = prefs.getString("tlsWhy", "");
            r.names = prefs.getString("tlsNames", "");
            r.useName = prefs.getString("tlsUseName", "");
            r.fingerprint = prefs.getString("tlsFingerprint", "");
            r.own = prefs.getBoolean("tlsOwn", false);
            n.last = r;
        }
        return n;
    }

    public void setUser(String u) { prefs.edit().putString("user", u == null ? "" : u.trim()).commit(); }
    public void setPassword(String p) { prefs.edit().putString("password", p == null ? "" : p).commit(); }
    public boolean setPrefix(String p) {
        String t = p == null ? "" : p.trim();
        if (!Mqtt.validTopicPrefix(t)) return false;
        prefs.edit().putString("prefix", t).commit();
        return true;
    }
    public boolean setDiscovery(String p) {
        String t = p == null ? "" : p.trim();
        if (!Mqtt.validTopicPrefix(t)) return false;
        prefs.edit().putString("discovery", t).commit();
        return true;
    }
    // ---- 0.5.0: each entity on or off, key "sensor.<key>" (Bridge.keys()); Bridge.DEFAULT_OFF are off unless set

    /** Every entity's key, in Home Assistant's order. */
    public static String[] sensorKeys() { return Bridge.keys(); }
    /** The entity's name as Home Assistant shows it (null for an unknown key). */
    public static String sensorName(String key) { return Bridge.name(key); }
    /** Whether the entity is published (its default when never set: on, except Bridge.DEFAULT_OFF). */
    public boolean sensorOn(String key) { return prefs.getBoolean("sensor." + key, !Bridge.DEFAULT_OFF.contains(key)); }
    /** false for an unknown key (nothing stored). */
    public boolean setSensorOn(String key, boolean on) {
        if (Bridge.name(key) == null) return false;
        prefs.edit().putBoolean("sensor." + key, on).commit();
        return true;
    }
    /** The keys switched off. */
    public String[] disabledSensors() {
        java.util.List<String> off = new java.util.ArrayList<>();
        for (String k : sensorKeys()) if (!sensorOn(k)) off.add(k);
        return off.toArray(new String[0]);
    }

    public void setLastStop(String s) { prefs.edit().putString("lastStop", s == null ? "" : s).commit(); }
}

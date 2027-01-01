package dev.ex5.carkit.wifi;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

/**
 * Is the head unit's Wi-Fi radio a hotspot right now (on the car: Android Auto's wireless projection, started by the
 * car's com.ecarx.connectivityservice), and what is the hotspot's own address?
 *
 * Two sources, both open to an ordinary app:
 *   - Android's sticky broadcast android.net.wifi.WIFI_AP_STATE_CHANGED (extra "wifi_state": 13 enabled, 11
 *     disabled, 12 enabling, 10 disabling, 14 failed). Android 11 sends it sticky to every user;
 *   - the network interfaces: an interface that is up, has an IPv4 address and is a soft-AP interface by its name
 *     (ap0, swlan0, softap0, wlan1 and the like), and is not the Wi-Fi station's own address.
 * The broadcast decides when it is there; the interfaces give the address (and decide when the broadcast is not).
 */
public final class SoftAp {
    private SoftAp() { }

    public static final String ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED";
    public static final int ENABLED = 13, ENABLING = 12;

    /** The hotspot as found: its own IPv4 address and prefix length. */
    public static final class Info {
        public final Inet4Address address;
        public final int prefix;
        public final String iface;
        Info(Inet4Address address, int prefix, String iface) { this.address = address; this.prefix = prefix; this.iface = iface; }
        @Override public String toString() { return address.getHostAddress() + "/" + prefix + " on " + iface; }
    }

    /** The last WIFI_AP_STATE_CHANGED state (sticky), or -1 when there is none. */
    public static int broadcastState(Context context) {
        try {
            Intent i = context.registerReceiver(null, new IntentFilter(ACTION));
            return i == null ? -1 : i.getIntExtra("wifi_state", -1);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** Is the radio a hotspot now? */
    public static boolean on(Context context) {
        int s = broadcastState(context);
        if (s == ENABLED || s == ENABLING) return true;
        if (s >= 0) return false;
        return find(null) != null;
    }

    /** The hotspot's own address, or null when there is none (or it has no address yet). */
    public static Info info(Context context, Inet4Address station) {
        int s = broadcastState(context);
        if (s >= 0 && s != ENABLED) return null;
        return find(station);
    }

    static Info find(Inet4Address station) {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || !apName(ni.getName())) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    if (station != null && station.equals(a)) continue;
                    return new Info((Inet4Address) a, ia.getNetworkPrefixLength(), ni.getName());
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Interface names Android and the Wi-Fi drivers give a soft AP. wlan0 is the station; wlan1 and up may be the AP. */
    public static boolean apName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.US);
        return n.matches("ap\\d+") || n.matches("swlan\\d+") || n.matches("softap\\d*") || n.matches("wlan[1-9]\\d*") || n.matches("wifi_ap\\d*");
    }
}

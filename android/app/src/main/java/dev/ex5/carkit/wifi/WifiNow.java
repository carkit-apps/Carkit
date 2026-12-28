package dev.ex5.carkit.wifi;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The connected Wi-Fi as far as Android 11 lets an ordinary app read it: the name from WifiInfo (hidden without the
 * location permission), and the kind of protection from the scan results of that name (Android 11's WifiInfo does
 * not give it, and the saved networks are not handed to apps since Android 10). When several networks of that name
 * are around, the weakest protection counts (HomeCheck.weakest).
 *
 * Whether Wi-Fi is connected at all is not taken from WifiInfo alone. Seen on the car: Carkit had
 * ACCESS_FINE_LOCATION but not ACCESS_BACKGROUND_LOCATION, and while none of its screens was in front Android 11 gave
 * it a WifiInfo with the network id -1 and the name "<unknown ssid>" (appops: "COARSE_LOCATION: foreground") although
 * the head unit was connected to the home Wi-Fi. 0.3.0 took that for "not connected" and closed ADB a minute later.
 * So "connected" also comes from ConnectivityManager (a network with TRANSPORT_WIFI is up; it needs no location), and
 * from WifiInfo's supplicant state with an IP address (neither is hidden). Connected with a hidden name reads as
 * ssid "" (HomeCheck: NAME_UNREADABLE, which counts as neither home nor away). 0.7.1: "connected" needs an address
 * (WifiInfo's IP, or a CONNECTED network with IPv4): associated without one is the stuck link, not connected.
 */
public final class WifiNow {
    private WifiNow() { }

    static final String UNKNOWN_SSID = "<unknown ssid>";

    @SuppressWarnings("deprecation")
    public static HomeCheck.Network read(WifiManager wifi, ConnectivityManager connectivity) {
        HomeCheck.Network n = new HomeCheck.Network();
        try {
            WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
            String s = info == null ? "" : WifiRules.norm(info.getSSID());
            boolean completed = info != null && info.getSupplicantState() == SupplicantState.COMPLETED;
            n = decide(info != null && info.getNetworkId() != -1 ? s : "", completed, info != null && info.getIpAddress() != 0, wifiNetworkUp(connectivity));
            if (n.ssid != null && !n.ssid.isEmpty()) n.security = security(results(wifi), n.ssid);
        } catch (RuntimeException ignored) { }
        return n;
    }

    /**
     * The decision, without Android (desk-tested): name = the name WifiInfo gives ("" when hidden: network id -1, or
     * "<unknown ssid>"); completed = its supplicant state is COMPLETED; ip = it has an IP address; up = ConnectivityManager
     * has a Wi-Fi network up.
     */
    public static HomeCheck.Network decide(String name, boolean completed, boolean ip, boolean up) {
        HomeCheck.Network n = new HomeCheck.Network();
        String s = name == null ? "" : WifiRules.norm(name);
        boolean readable = !s.isEmpty() && !UNKNOWN_SSID.equals(s);
        if (readable && ((completed && ip) || up)) {      // 0.7.1: associated without an address is not connected (a stuck link)
            n.ssid = s;
            n.how = "WifiInfo";
        } else if (up) {
            n.ssid = "";
            n.how = "ConnectivityManager: a Wi-Fi network is up";
        } else if (completed && ip) {
            n.ssid = "";
            n.how = "WifiInfo: associated, with an IP address";
        }
        return n;
    }

    /**
     * Does ConnectivityManager have a Wi-Fi network up (with or without internet; not a VPN on top of one)? 0.7.1: only
     * a network with an IPv4 address counts. Android lists a Wi-Fi network from the association
     * on: network 102 was listed for 20 minutes in state UNKNOWN without an address, and Carkit logged
     * "connected" while the link was stuck. None of these reads needs the location permission.
     */
    @SuppressWarnings("deprecation")
    public static boolean wifiNetworkUp(ConnectivityManager connectivity) {
        if (connectivity == null) return false;
        try {
            Network[] all = connectivity.getAllNetworks();
            if (all == null) return false;
            for (Network net : all) {
                NetworkCapabilities c = connectivity.getNetworkCapabilities(net);
                if (c == null || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                // The address alone decides. NetworkInfo is not asked: Android shows it as BLOCKED (isConnected false)
                // to an app whose own traffic is held back (doze, standby, data saver) while the link is fine, and
                // ADB on request must not close on that.
                if (ipv4(connectivity, net) != null) return true;
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    /** The network's own IPv4 address (not loopback), or null. */
    static java.net.Inet4Address ipv4(ConnectivityManager connectivity, Network net) {
        android.net.LinkProperties lp = connectivity.getLinkProperties(net);
        if (lp == null) return null;
        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
            if (la.getAddress() instanceof java.net.Inet4Address && !la.getAddress().isLoopbackAddress()) return (java.net.Inet4Address) la.getAddress();
        }
        return null;
    }

    /** The Wi-Fi network as ConnectivityManager has it (for a socket that must go over the Wi-Fi), or null. */
    public static Network wifiNetwork(ConnectivityManager connectivity) {
        if (connectivity == null) return null;
        try {
            Network[] all = connectivity.getAllNetworks();
            if (all == null) return null;
            for (Network net : all) {
                NetworkCapabilities c = connectivity.getNetworkCapabilities(net);
                if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return net;
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** The head unit's own IPv4 address on the Wi-Fi network it is connected to (station, not a hotspot), or null. */
    public static java.net.Inet4Address wifiAddress(ConnectivityManager connectivity) {
        Network net = wifiNetwork(connectivity);
        if (net == null) return null;
        try {
            android.net.LinkProperties lp = connectivity.getLinkProperties(net);
            if (lp == null) return null;
            for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof java.net.Inet4Address && !la.getAddress().isLoopbackAddress()) return (java.net.Inet4Address) la.getAddress();
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** The weakest protection among the scan results called ssid; null when none is called that. */
    static String security(List<ScanResult> results, String ssid) {
        List<String> kinds = new ArrayList<>();
        for (ScanResult r : results) {
            if (r.SSID != null && WifiRules.same(r.SSID, ssid)) kinds.add(HomeCheck.security(r.capabilities));
        }
        return HomeCheck.weakest(kinds);
    }

    public static List<ScanResult> results(WifiManager wifi) {
        try {
            List<ScanResult> r = wifi == null ? null : wifi.getScanResults();
            return r == null ? Collections.<ScanResult>emptyList() : r;
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
    }

    /** The home Wi-Fi as the scan results show it (its name, and the weakest protection of that name), or null. */
    public static HomeCheck.Network inScan(WifiManager wifi, HomeCheck.Rules rules) {
        List<ScanResult> all = results(wifi);
        String sec = security(all, rules.home);
        if (sec == null) return null;
        return new HomeCheck.Network(WifiRules.norm(rules.home), sec);
    }

    /** Is the home Wi-Fi among the scan results, and does it pass the home check? */
    public static boolean seen(WifiManager wifi, HomeCheck.Rules rules) {
        HomeCheck.Network n = inScan(wifi, rules);
        return n != null && HomeCheck.check(rules, n).home();
    }
}

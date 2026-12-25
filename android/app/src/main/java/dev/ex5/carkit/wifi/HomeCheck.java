package dev.ex5.carkit.wifi;

import java.util.Locale;

/**
 * Is this Wi-Fi the home Wi-Fi? Used by "Keep ADB open" (only on the home Wi-Fi) and by "Wi-Fi at home". No Android
 * in it: WifiNow reads the network.
 *
 * The name alone is not enough: anyone can open a hotspot called "HomeWiFi". So the network counts as home only when
 *   1. its name is the home name, and
 *   2. it is secured with a password: WPA2/WPA3 personal (PSK or SAE), or enterprise (EAP). Open networks and OWE
 *      ("enhanced open", encrypted but without a password) do not count, nor does WEP.
 * That is what protects: a hotspot that copies the name and uses WPA would need the home password, or Android would
 * not join it. Nothing else is looked at.
 *
 * The protection is read from Android's scan results for networks of that name, and the weakest one counts: if any
 * network called "HomeWiFi" around has no password, the connected one is not taken for home either (an open copy of
 * the name nearby could be the one the head unit joined). Android itself does not join an open network in place of
 * a saved one with a password, but this check does not rely on that.
 */
public final class HomeCheck {
    public static final String OPEN = "open", OWE = "OWE", PSK = "WPA-PSK", SAE = "WPA3-SAE", EAP = "EAP", WEP = "WEP";

    public static final int HOME = 0, NOT_CONNECTED = 1, NAME_UNREADABLE = 2, OTHER = 3, NOT_SECURED = 4, SECURITY_UNKNOWN = 5;

    /** The Wi-Fi as read. */
    public static final class Network {
        /** null = not connected; "" = connected, but the name may not be read. */
        public String ssid;
        /** OPEN, OWE, WEP, PSK, SAE, EAP (the weakest among the scan results of that name), or null when not known. */
        public String security;
        /** How "connected" was found, for the log (WifiInfo; or ConnectivityManager when the name is hidden). */
        public String how = "";

        public Network() { }
        public Network(String ssid, String security) { this.ssid = ssid; this.security = security; }
    }

    /** What home is. */
    public static final class Rules {
        public String home = "";
        /** Tests only (the emulator's network is open): an open network may be home. */
        public boolean allowOpenForTest;
    }

    public static final class Result {
        public int verdict;
        public boolean nameOk, securedOk;
        /** What was checked and how it came out, for the log and the screen. */
        public String text;
        public boolean home() { return verdict == HOME; }
        /**
         * Connected to a Wi-Fi, but whether it is home cannot be told: its name is hidden from Carkit (Android 11 hides
         * it from an app without background location while none of its screens is in front; seen on the car
         *), or the name is home's and its protection is not known yet. Neither home nor away: nothing that
         * depends on home is changed because of it.
         */
        public boolean unknown() { return verdict == NAME_UNREADABLE || verdict == SECURITY_UNKNOWN; }
    }

    public static Result check(Rules r, Network n) {
        Result out = new Result();
        String home = "\"" + WifiRules.norm(r.home) + "\"";
        if (n == null || n.ssid == null) {
            out.verdict = NOT_CONNECTED;
            out.text = "not connected to any Wi-Fi";
            return out;
        }
        if (n.ssid.isEmpty()) {
            out.verdict = NAME_UNREADABLE;
            out.text = "connected to a Wi-Fi whose name cannot be read (Android hides it: background location is not given to Carkit, or location is off)";
            return out;
        }
        String name = "\"" + WifiRules.norm(n.ssid) + "\"";
        if (WifiRules.norm(r.home).isEmpty() || !WifiRules.same(n.ssid, r.home)) {
            out.verdict = OTHER;
            out.text = "connected to " + name + ", which is not the home Wi-Fi " + home;
            return out;
        }
        out.nameOk = true;
        String t = "connected to " + name + ": name: yes";
        if (n.security == null) {
            out.verdict = SECURITY_UNKNOWN;
            out.text = t + "; password: not known yet (no scan result for this name)";
            return out;
        }
        boolean secured = secured(n.security);
        if (!secured && !(r.allowOpenForTest && (OPEN.equals(n.security) || OWE.equals(n.security)))) {
            out.verdict = NOT_SECURED;
            out.text = t + "; password: NO (" + (OPEN.equals(n.security) ? "an open network" : OWE.equals(n.security) ? "OWE: encrypted, but no password"
                    : n.security + ": not a protection Carkit trusts") + "): not home, whatever its name";
            return out;
        }
        out.securedOk = true;
        out.verdict = HOME;
        out.text = t + "; password: " + (secured ? "yes (" + n.security + ")" : "no, but open networks are allowed for a test");
        return out;
    }

    public static boolean secured(String security) {
        return PSK.equals(security) || SAE.equals(security) || EAP.equals(security);
    }

    /** ScanResult.capabilities ("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]") as one of OPEN, OWE, WEP, PSK, SAE, EAP. */
    public static String security(String capabilities) {
        if (capabilities == null) return null;
        String c = capabilities.toUpperCase(Locale.US);
        if (c.contains("SAE")) return SAE;
        if (c.contains("PSK")) return PSK;
        if (c.contains("EAP")) return EAP;
        if (c.contains("OWE")) return OWE;
        if (c.contains("WEP")) return WEP;      // a password, but one that is broken: not counted as secured
        return OPEN;
    }

    /** The weakest of several protections (the scan results of one name): one without a password wins; null if none. */
    public static String weakest(Iterable<String> securities) {
        String out = null;
        for (String s : securities) {
            if (s == null) continue;
            if (!secured(s)) return s;
            if (out == null || PSK.equals(s)) out = s;
        }
        return out;
    }
}

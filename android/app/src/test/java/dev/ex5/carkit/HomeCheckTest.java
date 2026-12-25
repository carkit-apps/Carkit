package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiNow;

/** "Is this the home Wi-Fi?": the home name, on a network with a password. Nothing else. */
public class HomeCheckTest {
    HomeCheck.Rules rules;

    @Before public void setUp() {
        rules = TestHome.rules();
        rules.home = "HomeWiFi";
    }

    private HomeCheck.Result at(String ssid, String security) {
        return HomeCheck.check(rules, new HomeCheck.Network(ssid, security));
    }

    @Test public void theHomeNameWithAPassword_isHome_andSaysSo() {
        HomeCheck.Result r = at("HomeWiFi", HomeCheck.PSK);
        assertTrue(r.home());
        assertTrue(r.nameOk && r.securedOk);
        assertEquals("connected to \"HomeWiFi\": name: yes; password: yes (WPA-PSK)", r.text);
    }

    @Test public void wpa3AndEnterprise_countAsAPassword() {
        assertTrue(at("HomeWiFi", HomeCheck.SAE).home());
        assertTrue(at("HomeWiFi", HomeCheck.EAP).home());
    }

    @Test public void anOpenNetworkCalledHomeWiFi_isNotHome() {
        HomeCheck.Result r = at("HomeWiFi", HomeCheck.OPEN);
        assertEquals(HomeCheck.NOT_SECURED, r.verdict);
        assertTrue(r.nameOk);
        assertFalse(r.securedOk);
        assertTrue(r.text.contains("password: NO (an open network): not home, whatever its name"));
    }

    @Test public void oweAndWep_areNotAPassword() {
        assertEquals(HomeCheck.NOT_SECURED, at("HomeWiFi", HomeCheck.OWE).verdict);
        assertTrue(at("HomeWiFi", HomeCheck.OWE).text.contains("OWE: encrypted, but no password"));
        assertEquals(HomeCheck.NOT_SECURED, at("HomeWiFi", HomeCheck.security("[WEP][ESS]")).verdict);
    }

    @Test public void severalNetworksOfTheName_theWeakestCounts_anOpenCopyNearbyMeansNotHome() {
        assertEquals(HomeCheck.PSK, HomeCheck.weakest(Arrays.asList(HomeCheck.PSK, HomeCheck.PSK)));   // a home's two access points
        assertEquals(HomeCheck.PSK, HomeCheck.weakest(Arrays.asList(HomeCheck.SAE, HomeCheck.PSK)));
        assertEquals(HomeCheck.OPEN, HomeCheck.weakest(Arrays.asList(HomeCheck.PSK, HomeCheck.OPEN, HomeCheck.SAE)));
        assertEquals(HomeCheck.OWE, HomeCheck.weakest(Arrays.asList(HomeCheck.OWE, HomeCheck.PSK)));
        assertEquals(HomeCheck.EAP, HomeCheck.weakest(Collections.singletonList(HomeCheck.EAP)));
        assertNull(HomeCheck.weakest(Collections.<String>emptyList()));
        assertFalse(at("HomeWiFi", HomeCheck.weakest(Arrays.asList(HomeCheck.PSK, HomeCheck.OPEN))).home());
    }

    @Test public void anotherName_notConnected_nameUnreadable_protectionUnknown() {
        assertEquals(HomeCheck.OTHER, at("Cafe", HomeCheck.PSK).verdict);
        assertEquals(HomeCheck.NOT_CONNECTED, at(null, null).verdict);
        assertEquals(HomeCheck.NAME_UNREADABLE, at("", null).verdict);
        HomeCheck.Result r = at("HomeWiFi", null);
        assertEquals(HomeCheck.SECURITY_UNKNOWN, r.verdict);
        assertFalse(r.home());
        assertTrue(r.text.contains("password: not known yet (no scan result for this name)"));
    }

    @Test public void quotesAroundTheName_doNotMatter_butTheCaseDoes() {
        assertTrue(at("\"HomeWiFi\"", HomeCheck.PSK).home());
        assertEquals("Wi-Fi names are case-sensitive", HomeCheck.OTHER, at("homewifi", HomeCheck.PSK).verdict);
    }

    @Test public void noHomeNameSet_nothingIsHome() {
        rules.home = "";
        assertEquals(HomeCheck.OTHER, at("HomeWiFi", HomeCheck.PSK).verdict);
    }

    @Test public void openAllowedForATest_only_whenAskedFor() {
        assertFalse(at("HomeWiFi", HomeCheck.OPEN).home());
        rules.allowOpenForTest = true;
        HomeCheck.Result r = at("HomeWiFi", HomeCheck.OPEN);
        assertTrue(r.home());
        assertTrue(r.text.contains("password: no, but open networks are allowed for a test"));
        assertFalse("WEP is not allowed even then", at("HomeWiFi", HomeCheck.WEP).home());
    }

    @Test public void securityFromTheScanResultsCapabilities() {
        assertEquals(HomeCheck.PSK, HomeCheck.security("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"));
        assertEquals(HomeCheck.SAE, HomeCheck.security("[RSN-PSK+SAE-CCMP][ESS]"));
        assertEquals(HomeCheck.SAE, HomeCheck.security("[RSN-SAE-CCMP][ESS][MFPR]"));
        assertEquals(HomeCheck.EAP, HomeCheck.security("[WPA2-EAP-CCMP][ESS]"));
        assertEquals(HomeCheck.OWE, HomeCheck.security("[RSN-OWE-CCMP][ESS]"));
        assertEquals(HomeCheck.WEP, HomeCheck.security("[WEP][ESS]"));
        assertEquals(HomeCheck.OPEN, HomeCheck.security("[ESS]"));
        assertEquals(HomeCheck.OPEN, HomeCheck.security(""));
        assertNull(HomeCheck.security(null));
    }

    // ---- 0.4.0: connected or not is not read from the name (WifiNow.decide)

    @Test public void theNameHiddenByAndroid_butWifiUp_isConnectedWithAHiddenName_unknown() {
        // As on the car: network id -1 and "<unknown ssid>", ConnectivityManager has the Wi-Fi up.
        HomeCheck.Network n = WifiNow.decide("<unknown ssid>", true, true, true);
        assertEquals("", n.ssid);
        assertTrue(n.how.contains("ConnectivityManager"));
        HomeCheck.Result r = HomeCheck.check(rules, n);
        assertEquals(HomeCheck.NAME_UNREADABLE, r.verdict);
        assertTrue(r.unknown());
        assertFalse(r.home());
        // ConnectivityManager not answering, but WifiInfo associated with an address: still connected.
        assertEquals("", WifiNow.decide("", true, true, false).ssid);
    }

    @Test public void noWifiNetworkAndNotAssociated_isNotConnected() {
        assertNull(WifiNow.decide("<unknown ssid>", false, false, false).ssid);
        assertNull(WifiNow.decide("", false, true, false).ssid);
        assertEquals(HomeCheck.NOT_CONNECTED, HomeCheck.check(rules, WifiNow.decide("", false, false, false)).verdict);
        assertFalse(HomeCheck.check(rules, WifiNow.decide("", false, false, false)).unknown());
    }

    @Test public void aReadableName_isTaken_withOrWithoutConnectivityManager() {
        assertEquals("HomeWiFi", WifiNow.decide("\"HomeWiFi\"", true, true, false).ssid);
        assertEquals("HomeWiFi", WifiNow.decide("\"HomeWiFi\"", false, false, true).ssid);
        assertNull("only remembered, not associated, no Wi-Fi network: not connected", WifiNow.decide("\"HomeWiFi\"", false, false, false).ssid);
    }

    @Test public void associatedWithoutAnAddress_isNotConnected_theStuckLinkOf18December() {
        // 0.7.1: supplicant COMPLETED with the home name, no IP, and no CONNECTED Wi-Fi network with IPv4 (WifiNow
        // .wifiNetworkUp is false then): 0.6.7 logged "connected to" home while the link was stuck.
        assertNull(WifiNow.decide("\"HomeWiFi\"", true, false, false).ssid);
        assertEquals(HomeCheck.NOT_CONNECTED, HomeCheck.check(rules, WifiNow.decide("\"HomeWiFi\"", true, false, false)).verdict);
        // the name hidden (no background location) and stuck: not connected either, not "name unreadable"
        assertNull(WifiNow.decide("<unknown ssid>", true, false, false).ssid);
        // the name hidden and a CONNECTED network with an address: connected, the name unreadable (as before)
        assertEquals(HomeCheck.NAME_UNREADABLE, HomeCheck.check(rules, WifiNow.decide("<unknown ssid>", true, false, true)).verdict);
    }

    @Test public void unknown_isTheHiddenNameOrTheProtectionNotKnownYet_only() {
        assertTrue(at("", HomeCheck.PSK).unknown());
        assertTrue(at("HomeWiFi", null).unknown());
        assertFalse(at("HomeWiFi", HomeCheck.PSK).unknown());
        assertFalse(at("HomeWiFi", HomeCheck.OPEN).unknown());
        assertFalse(at("cafe", HomeCheck.PSK).unknown());
    }
}

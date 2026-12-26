package dev.ex5.carkit;

import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiRules;

/**
 * 0.7.0: the app has no home network until one is written in, so the tests set theirs: a neutral name.
 */
final class TestHome {
    static final String NAME = "HomeWiFi";

    static AdbKeeper.Config adb() { AdbKeeper.Config c = new AdbKeeper.Config(); c.home.home = NAME; return c; }
    static HomeCheck.Rules rules() { HomeCheck.Rules r = new HomeCheck.Rules(); r.home = NAME; return r; }
    static WifiRules.Config wifi() { WifiRules.Config c = new WifiRules.Config(); c.home = NAME; return c; }
}

package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.wifi.HomeCheck;

/** The rules of "Keep ADB open", run against a pretend head unit and a clock the test moves. */
public class AdbKeeperTest {

    /** A head unit: the setting, who may write it, ADB's port, and timers that fire when the test lets time pass. */
    static final class Unit implements AdbKeeper.Host {
        long wall = 1_800_000_000_000L, elapsed = 60_000, boot = 7;
        int value = 0;                 // adb_enabled
        String network = "HomeWiFi";     // the Wi-Fi it is on (null = none, "" = name not readable); at home by default
        String security = HomeCheck.PSK;
        int scans;
        boolean permission = true;
        boolean takesWrites = true;    // false: the system refuses (a restricted Android user)
        boolean carWinsAtOnce;         // the write is taken, but the setting reads 0 again straight away
        boolean portFollows = true;    // the port answers whenever adb_enabled is 1
        boolean portAnswers;           // used when portFollows is false
        int port = 5566;               // what the properties name (0 = none)
        boolean dropsWrites;           // the call is accepted, the value is not kept (a user restriction)
        int lastCheckedPort;
        int puts, saves;
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        final List<String> writes = new ArrayList<>();   // everything ever written, to prove it is only ever "1"
        AdbKeeper keeper;

        @Override public long wall() { return wall; }
        @Override public long elapsed() { return elapsed; }
        @Override public long bootId() { return boot; }
        @Override public boolean permission() { return permission; }
        @Override public int adbEnabled() { return value; }
        @Override public boolean putAdbEnabled(int v) {
            puts++;
            writes.add("adb_enabled=" + v);
            if (!permission || !takesWrites) return false;
            if (!carWinsAtOnce && !dropsWrites) value = v;
            return true;
        }
        @Override public HomeCheck.Network wifi() { return new HomeCheck.Network(network, network == null ? null : security); }
        @Override public void scan() { scans++; }
        @Override public int port() { return port; }
        @Override public boolean listening(int port) { lastCheckedPort = port; return portFollows ? value == 1 : portAnswers; }
        @Override public String facts() { return "facts"; }
        @Override public void later(String timer, long delayMs) { timers.put(timer, elapsed + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(AdbKeeper.Saved saved) { saves++; }

        /** Lets time pass and fires the timers that come due, in order. */
        void pass(long ms) {
            long end = elapsed + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                long at = timers.remove(next);
                wall += at - elapsed;
                elapsed = at;
                keeper.onTimer(next);
            }
            wall += end - elapsed;
            elapsed = end;
        }

        /** The car (or anyone) writes the setting; Android tells the app. */
        void carSets(int v) {
            value = v;
            keeper.onSettingChanged();
        }

        boolean logged(String part) {
            for (String l : log) if (l.contains(part)) return true;
            return false;
        }
        /** No timer is waiting but the periodic look, which always is. */
        boolean idle() {
            for (String t : timers.keySet()) if (!AdbKeeper.T_PERIODIC.equals(t)) return false;
            return true;
        }
        int count(String part) {
            int n = 0;
            for (String l : log) if (l.contains(part)) n++;
            return n;
        }
    }

    Unit unit;
    AdbKeeper.Config config;
    AdbKeeper.Saved saved;

    @Before public void setUp() {
        unit = new Unit();
        config = TestHome.adb();
        saved = new AdbKeeper.Saved();
    }

    void start() {
        unit.keeper = new AdbKeeper(unit, config, saved);
        unit.keeper.start();
    }

    @Test public void offAtStart_isSwitchedOnAfterTheDelay_once() {
        start();
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.PENDING, unit.keeper.status().state);
        unit.pass(AdbKeeper.DELAY_MS - 1);
        assertEquals("not before the delay is over", 0, unit.puts);
        unit.pass(1);
        assertEquals(1, unit.puts);
        assertEquals(1, unit.value);
        assertEquals(AdbKeeper.ON, unit.keeper.status().state);
        assertEquals(1, unit.keeper.status().sinceStart);
        assertEquals(unit.wall, unit.keeper.status().lastAt);
        unit.keeper.onSettingChanged();      // Android reports the app's own write
        unit.pass(60_000);
        assertEquals("its own write does not make it write again", 1, unit.puts);
    }

    @Test public void alreadyOn_nothingIsWritten() {
        unit.value = 1;
        start();
        unit.pass(10 * 60_000);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.ON, unit.keeper.status().state);
        assertTrue(unit.idle());
    }

    @Test public void theCarSwitchesItOff_itIsSwitchedBackOn() {
        unit.value = 1;
        start();
        unit.carSets(0);
        assertEquals(0, unit.puts);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.puts);
        assertEquals(1, unit.value);
        assertTrue(unit.logged("adb_enabled set to 1 (1st time"));
    }

    @Test public void backToOneByItselfDuringTheDelay_nothingIsWritten() {
        unit.value = 1;
        start();
        unit.carSets(0);
        unit.pass(1_000);
        unit.carSets(1);
        unit.pass(60_000);
        assertEquals(0, unit.puts);
        assertTrue(unit.logged("adb_enabled is 1 again"));
        assertTrue(unit.idle());
    }

    @Test public void severalChangesDuringTheDelay_oneWrite() {
        unit.value = 1;
        start();
        unit.carSets(0);
        unit.pass(500);
        unit.keeper.onSettingChanged();
        unit.pass(500);
        unit.keeper.onSettingChanged();
        unit.pass(60_000);
        assertEquals(1, unit.puts);
    }

    @Test public void afterSwitchingOn_itLooksAtThePort_andSaysSo() {
        start();
        unit.pass(AdbKeeper.DELAY_MS + AdbKeeper.CHECK_MS);
        assertTrue(unit.logged("5 s after switching it on: adb_enabled=1, 127.0.0.1:5566 answers"));
        assertEquals(1, unit.keeper.status().listening);
        assertFalse(unit.logged("NO LISTENER"));
        assertTrue("no second look when the first found the port", unit.idle());
    }

    @Test public void thePortDoesNotComeBack_itLooksTwice_andSaysTheSettingAloneIsNotEnough() {
        unit.portFollows = false;
        unit.portAnswers = false;
        start();
        unit.pass(AdbKeeper.DELAY_MS + AdbKeeper.CHECK_MS);
        assertTrue(unit.logged("5 s after switching it on: adb_enabled=1, 127.0.0.1:5566 does NOT answer"));
        assertFalse(unit.logged("NO LISTENER"));
        unit.pass(AdbKeeper.CHECK_AGAIN_MS - AdbKeeper.CHECK_MS);
        assertTrue(unit.logged("20 s after switching it on"));
        assertTrue(unit.logged("NO LISTENER"));
        assertEquals(0, unit.keeper.status().listening);
        unit.pass(10 * 60_000);
        assertEquals("a silent port does not make it write again", 1, unit.puts);
    }

    @Test public void thePortComesBackLate_theSecondLookFindsIt() {
        unit.portFollows = false;
        start();
        unit.pass(AdbKeeper.DELAY_MS + AdbKeeper.CHECK_MS);
        unit.portAnswers = true;
        unit.pass(AdbKeeper.CHECK_AGAIN_MS);
        assertTrue(unit.logged("20 s after switching it on: adb_enabled=1, 127.0.0.1:5566 answers"));
        assertFalse(unit.logged("NO LISTENER"));
    }

    @Test public void aFightWithTheCar_stopsAfterTenTimes_andStaysStopped() {
        unit.value = 1;
        start();
        for (int i = 0; i < 30; i++) {
            unit.carSets(0);
            unit.pass(AdbKeeper.DELAY_MS + 2_000);
        }
        assertEquals(AdbKeeper.MAX_PER_START, unit.puts);
        assertEquals(0, unit.value);
        assertTrue(unit.keeper.status().gaveUp);
        assertEquals(AdbKeeper.GAVE_UP, unit.keeper.status().state);
        assertEquals(1, unit.count("STOPPED"));
        assertTrue(unit.logged("Carkit has changed it back 10 times in a row, each within 10 min of the one before"));
        unit.pass(3 * 60 * 60_000);
        unit.carSets(0);
        unit.pass(60_000);
        assertEquals("not again hours later either, in the same start of the head unit", AdbKeeper.MAX_PER_START, unit.puts);
        assertEquals("and the log is not filled with it", 1, unit.count("left alone: Carkit has stopped"));
    }

    /** Set to 1, and about half an hour later back to 0 with the screen going off, no restart. */
    @Test public void theCarResettingItAtTheEndOfEveryDrive_isNotAFight_itIsSetAgainEveryTime() {
        unit.value = 1;
        start();
        for (int i = 0; i < 25; i++) {
            unit.carSets(0);
            unit.pass(30 * 60_000);
        }
        assertEquals("every reset is undone: 30 min apart is not a fight", 25, unit.puts);
        assertFalse(unit.keeper.status().gaveUp);
        assertEquals(1, unit.value);
        assertEquals(25, unit.count("RESET at "));
        assertTrue(unit.logged("not a fight, the count starts again"));
        assertEquals(1, unit.keeper.status().sinceStart);
    }

    @Test public void aResetAndroidDidNotReport_isFoundByThePeriodicLook_loggedWithTheTime_andUndone() {
        unit.value = 1;
        start();
        unit.pass(20 * 60_000);
        unit.value = 0;                         // no notice from Android
        unit.pass(AdbKeeper.PERIODIC_MS);
        assertTrue(unit.logged("RESET at "));
        assertTrue(unit.logged("(noticed by the periodic check: Android had not told)"));
        assertTrue(unit.logged("(no restart in between)"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        assertEquals(1, unit.puts);
    }

    @Test public void theScreenGoingOff_isLooked_andTheResetSaysHowLongAfterCarkitSetIt_andTheScreen() {
        start();                                // 0 at the start: Carkit sets it
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        unit.keeper.onScreen(true);             // the state at the app's start: not logged as a change
        unit.pass(28 * 60_000 - 30_000);
        unit.keeper.onScreen(false);
        assertTrue(unit.logged("screen off; adb_enabled=1"));
        unit.pass(30_000);
        unit.value = 0;                         // the car, about when the screen went off
        unit.keeper.onScreen(false);            // no new event: nothing
        unit.keeper.onSettingChanged();
        String reset = null;
        for (String l : unit.log) if (l.startsWith("RESET at ")) reset = l;
        assertTrue(reset, reset.contains("adb_enabled went from 1 to 0 (noticed by Android's notice)"));
        assertTrue(reset, reset.contains("Carkit had set it to 1 at ") && reset.contains(", 28 min before"));
        assertTrue(reset, reset.contains("screen off since ") && reset.contains("(30 s)"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals("in \"only on home Wi-Fi\" at home: set again", 1, unit.value);
    }

    @Test public void theScreenComingOn_findsAResetThatCameWhileItSlept() {
        unit.value = 1;
        start();
        unit.keeper.onScreen(false);
        unit.value = 0;                         // while asleep: no notice handled
        unit.keeper.onScreen(true);
        assertTrue(unit.logged("(noticed by the screen coming on)"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
    }

    @Test public void off_thePeriodicLookNeverWrites() {
        config.mode = AdbKeeper.MODE_OFF;
        unit.value = 1;
        start();
        unit.value = 0;
        unit.pass(3 * AdbKeeper.PERIODIC_MS);
        unit.keeper.onScreen(true);
        assertEquals(0, unit.puts);
        assertFalse(unit.logged("RESET"));
    }

    @Test public void afterGivingUp_theNextStartOfTheHeadUnitTriesAgain() {
        unit.value = 1;
        start();
        for (int i = 0; i < 12; i++) { unit.carSets(0); unit.pass(5_000); }
        assertTrue(saved.gaveUp);
        // the head unit restarts: a new boot number, the clock since start begins again, the setting is 0
        unit.boot = 8;
        unit.elapsed = 40_000;
        unit.timers.clear();
        unit.value = 0;
        int before = unit.puts;
        start();
        assertFalse(unit.keeper.status().gaveUp);
        assertEquals(0, unit.keeper.status().sinceStart);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(before + 1, unit.puts);
        assertEquals(1, unit.value);
    }

    @Test public void theAppIsStartedAgainInTheSameStart_theCountGoesOn() {
        unit.value = 1;
        start();
        for (int i = 0; i < 6; i++) { unit.carSets(0); unit.pass(5_000); }
        assertEquals(6, unit.puts);
        unit.timers.clear();
        start();                              // same boot number, same Saved: the app's process was ended and started
        assertEquals(6, unit.keeper.status().sinceStart);
        for (int i = 0; i < 10; i++) { unit.carSets(0); unit.pass(5_000); }
        assertEquals("ten in all, not ten more", AdbKeeper.MAX_PER_START, unit.puts);
        assertTrue(unit.keeper.status().gaveUp);
    }

    @Test public void sameBootNumberButTimesFromTheFuture_countsAsANewStart() {
        saved.bootId = 7;
        saved.total = 9;
        saved.gaveUp = true;
        saved.lastElapsed = 5_000_000L;        // later than "now": left over from an earlier start
        start();
        assertFalse(unit.keeper.status().gaveUp);
        assertEquals(0, unit.keeper.status().sinceStart);
    }

    @Test public void afterGivingUp_switchingTheFunctionOffAndOnTriesAgain() {
        unit.value = 1;
        start();
        for (int i = 0; i < 12; i++) { unit.carSets(0); unit.pass(5_000); }
        assertTrue(unit.keeper.status().gaveUp);
        int before = unit.puts;
        AdbKeeper.Config off = TestHome.adb();
        off.mode = AdbKeeper.MODE_OFF;
        unit.keeper.setConfig(off);
        unit.keeper.setConfig(TestHome.adb());
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(before + 1, unit.puts);
        assertFalse(unit.keeper.status().gaveUp);
    }

    @Test public void switchedOff_nothingIsEverWritten() {
        config.mode = AdbKeeper.MODE_OFF;
        start();
        unit.pass(60_000);
        unit.carSets(1);
        unit.carSets(0);
        unit.pass(60 * 60_000);
        unit.keeper.recheck(true);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.OFF, unit.keeper.status().state);
        assertTrue(unit.logged("the mode is off, so it is left as it is"));
        assertTrue(unit.idle());
    }

    @Test public void switchedOffDuringTheDelay_theWriteDoesNotHappen() {
        unit.value = 1;
        start();
        unit.carSets(0);
        unit.pass(1_000);
        AdbKeeper.Config off = TestHome.adb();
        off.mode = AdbKeeper.MODE_OFF;
        unit.keeper.setConfig(off);
        unit.pass(60_000);
        assertEquals(0, unit.puts);
        assertEquals(0, unit.value);
    }

    @Test public void switchedOnWhileItIsOff_itIsSwitchedOn() {
        config.mode = AdbKeeper.MODE_OFF;
        start();
        unit.pass(60_000);
        unit.keeper.setConfig(TestHome.adb());
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.puts);
        assertEquals(1, unit.value);
    }

    @Test public void withoutThePermission_nothingIsWritten_andItSaysSoOnce() {
        unit.permission = false;
        start();
        unit.pass(60_000);
        unit.keeper.onSettingChanged();
        unit.keeper.recheck(false);
        unit.keeper.recheck(false);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.NO_PERMISSION, unit.keeper.status().state);
        assertFalse(unit.keeper.status().permission);
        assertEquals(1, unit.count("WRITE_SECURE_SETTINGS has not been given"));
    }

    @Test public void thePermissionIsGivenLater_theNextLookSwitchesItOn() {
        unit.permission = false;
        start();
        unit.pass(60_000);
        unit.permission = true;
        unit.pass(60_000);
        assertEquals("nothing tells the app that the permission came: it waits for the next look", 0, unit.puts);
        unit.keeper.recheck(false);            // the screen is opened, or the laptop asks
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.puts);
        assertEquals(1, unit.value);
    }

    @Test public void theSystemRefusesTheWrite_itSaysSo_andDoesNotLoop() {
        unit.takesWrites = false;
        start();
        unit.pass(10 * 60_000);
        assertEquals(1, unit.puts);
        assertEquals(AdbKeeper.REFUSED, unit.keeper.status().state);
        assertTrue(unit.logged("was NOT accepted by the system"));
        assertEquals("a refused write is not counted as switching it on", 0, unit.keeper.status().sinceStart);
    }

    @Test public void theSettingIsNotSetAtAll_countsAsOff() {
        unit.value = AdbKeeper.NOT_SET;
        start();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.puts);
        assertTrue(unit.logged("adb_enabled is not set"));
    }

    @Test public void theCarWinsAtOnce_everyWriteIsStillCounted() {
        unit.carWinsAtOnce = true;
        start();
        for (int i = 0; i < 30; i++) {
            unit.pass(AdbKeeper.DELAY_MS + 1_000);
            unit.keeper.onSettingChanged();
        }
        assertEquals(AdbKeeper.MAX_PER_START, unit.puts);
        assertTrue(unit.keeper.status().gaveUp);
    }

    @Test public void theSystemDropsTheValue_itSaysSo_andDoesNotLoop() {
        unit.dropsWrites = true;
        start();
        unit.pass(10 * 60_000);
        assertEquals("accepted once, not kept, and no change is reported: no second write", 1, unit.puts);
        assertEquals(AdbKeeper.REFUSED, unit.keeper.status().state);
        assertTrue(unit.logged("reads 0 straight after: the system did not keep it"));
    }

    @Test public void noPortConfigured_itLooksAt5566_andSaysSo() {
        unit.port = 0;
        unit.portFollows = false;
        start();
        unit.pass(AdbKeeper.DELAY_MS + AdbKeeper.CHECK_AGAIN_MS);
        assertEquals(5566, unit.lastCheckedPort);
        assertEquals(0, unit.keeper.status().port);
        assertTrue(unit.logged("no port configured"));
        assertTrue(unit.logged("NO LISTENER"));
        assertTrue(unit.logged("persist.adb.tcp.port and service.adb.tcp.port are empty"));
    }

    @Test public void theConfiguredPortIsTheOneLookedAt() {
        unit.port = 5577;
        start();
        unit.pass(AdbKeeper.DELAY_MS + AdbKeeper.CHECK_MS);
        assertEquals(5577, unit.lastCheckedPort);
        assertTrue(unit.logged("127.0.0.1:5577 answers"));
    }

    @Test public void everyChangeIsLoggedWithTheProperties() {
        unit.value = 1;
        start();
        unit.carSets(0);
        assertTrue(unit.logged("adb_enabled changed to 0; facts"));
    }

    @Test public void always_itOnlyEverWritesOne_onAnyNetwork() {
        config.mode = AdbKeeper.ALWAYS;
        unit.value = 1;
        unit.network = "cafe";
        start();
        for (int i = 0; i < 15; i++) { unit.carSets(i % 3 == 0 ? AdbKeeper.NOT_SET : 0); unit.pass(4_000); unit.carSets(1); }
        AdbKeeper.Config off = TestHome.adb();
        off.mode = AdbKeeper.MODE_OFF;
        unit.keeper.setConfig(off);
        AdbKeeper.Config always = TestHome.adb();
        always.mode = AdbKeeper.ALWAYS;
        unit.keeper.setConfig(always);
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.pass(60 * 60_000);
        assertFalse(unit.writes.isEmpty());
        for (String w : unit.writes) assertEquals("adb_enabled=1", w);
    }

    @Test public void lookingAgain_writesToTheLogOnlyWhenAskedTo() {
        unit.value = 1;
        start();
        int lines = unit.log.size();
        unit.keeper.recheck(false);
        assertEquals(lines, unit.log.size());
        unit.keeper.recheck(true);
        assertEquals(lines + 1, unit.log.size());
        assertTrue(unit.logged("adb_enabled=1, 127.0.0.1:5566 answers, may change it: yes"));
    }

    // ---- the modes. The default is "only on the home Wi-Fi" ("HomeWiFi"); the tests above run at home.

    @Test public void theDefaultIsOnlyOnTheHomeWifi() {
        assertEquals(AdbKeeper.HOME_ONLY, TestHome.adb().mode);
        assertEquals("", new AdbKeeper.Config().home.home);     // 0.7.0: no home until one is written in
        unit.value = 1;
        start();
        assertEquals(AdbKeeper.AT_HOME, unit.keeper.status().where);
        assertTrue(unit.logged("started: only on the home Wi-Fi \"HomeWiFi\""));
    }

    @Test public void homeOnly_anotherWifi_switchedOffAfterTheDelay_notCounted_andSaysWhy() {
        unit.value = 1;
        start();
        unit.network = "Cafe Free WiFi";
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AWAY, unit.keeper.status().where);
        assertTrue(unit.logged("connected to \"Cafe Free WiFi\", which is not the home Wi-Fi \"HomeWiFi\": ADB is closed (it has no password"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        assertEquals(List.of("adb_enabled=0"), unit.writes);
        assertEquals(AdbKeeper.CLOSED, unit.keeper.status().state);
        assertEquals("leaving home is not a fight", 0, unit.keeper.status().sinceStart);
        assertTrue(unit.logged("adb_enabled set to 0 (away from the home Wi-Fi \"HomeWiFi\"; not counted)"));
        unit.keeper.onSettingChanged();          // Android reports the app's own write
        unit.pass(60 * 60_000);
        assertEquals(1, unit.puts);
    }

    @Test public void homeOnly_wifiLost_closedOnlyAfterTheGrace() {
        unit.value = 1;
        start();
        unit.network = null;
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.NOT_KNOWN, unit.keeper.status().where);
        unit.pass(AdbKeeper.GRACE_MS - 1);
        assertEquals(0, unit.puts);
        assertEquals(1, unit.value);
        unit.pass(1 + AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        assertTrue(unit.logged("not on the home Wi-Fi \"HomeWiFi\" for 60 s (not connected): ADB is closed"));
    }

    @Test public void homeOnly_wifiBackWithinTheGrace_nothingIsWritten() {
        unit.value = 1;
        start();
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.pass(30_000);
        unit.network = "HomeWiFi";
        unit.keeper.onNetworkChanged();
        unit.pass(60 * 60_000);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.ON, unit.keeper.status().state);
    }

    @Test public void homeOnly_backHome_switchedOnAgain_notCounted() {
        unit.value = 1;
        start();
        unit.network = "phone-hotspot";
        unit.keeper.onNetworkChanged();
        unit.pass(AdbKeeper.DELAY_MS);
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.pass(2 * 60 * 60_000);              // driving
        assertEquals(0, unit.value);
        unit.network = "\"HomeWiFi\"";             // Android's quotes do not matter
        unit.keeper.onNetworkChanged();
        assertTrue(unit.logged("on the home Wi-Fi \"HomeWiFi\" again (connected to \"HomeWiFi\": name: yes; password: yes (WPA-PSK)"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        assertEquals(List.of("adb_enabled=0", "adb_enabled=1"), unit.writes);
        assertEquals(0, unit.keeper.status().sinceStart);
        assertTrue(unit.logged("adb_enabled set to 1 (on the home Wi-Fi \"HomeWiFi\" again; not counted)"));
    }

    @Test public void homeOnly_switchedOnByOthersWhileAway_switchedOffAgain_counted_upToTheCap() {
        unit.value = 1;
        start();
        unit.network = "cafe";
        unit.keeper.onNetworkChanged();
        unit.pass(AdbKeeper.DELAY_MS);
        for (int i = 0; i < 15; i++) { unit.carSets(1); unit.pass(AdbKeeper.DELAY_MS + 1_000); }
        assertEquals(1 + AdbKeeper.MAX_PER_START, unit.puts);
        assertTrue(unit.keeper.status().gaveUp);
        assertTrue(unit.logged("STOPPED: something keeps switching adb_enabled on while away from the home Wi-Fi"));
        for (String w : unit.writes) assertEquals("away, it only ever writes 0", "adb_enabled=0", w);
    }

    // ---- 0.4.0: the name hidden by Android (no background location; the car) is UNKNOWN, never away.
    // (0.3.0's test here, "the name cannot be read: not home, closed after the grace", is the behaviour that closed ADB
    // at home on the car; it is replaced by the ones below.)

    @Test public void homeOnly_theNameHiddenWhileOnWifi_isUnknown_adbNeverClosed_loggedOnce() {
        unit.value = 1;
        start();
        unit.network = "";                      // connected (ConnectivityManager), name hidden: "<unknown ssid>", id -1
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.UNKNOWN, unit.keeper.status().where);
        assertTrue(unit.logged("connected to a Wi-Fi whose name cannot be read (Android hides it: background location is not given to Carkit"));
        assertTrue(unit.logged("ADB is left exactly as it is (adb_enabled=1); it is not closed for this"));
        for (int i = 0; i < 20; i++) { unit.keeper.onNetworkChanged(); unit.pass(10 * 60_000); }   // callbacks, periodic looks, 3 h
        unit.keeper.onScreen(false);
        unit.pass(60 * 60_000);
        assertEquals(1, unit.value);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.LEFT_UNKNOWN, unit.keeper.status().state);
        assertEquals("said once", 1, unit.count("cannot be told, so ADB is left exactly as it is"));
        assertEquals("and the state once", 1, unit.count("left as it is: on a Wi-Fi that cannot be told"));
    }

    @Test public void homeOnly_theNameHidden_doesNotOpenEither() {
        unit.value = 0;
        unit.network = "";
        start();
        unit.pass(2 * 60 * 60_000);
        assertEquals(0, unit.puts);
        assertEquals(0, unit.value);
        assertEquals(AdbKeeper.UNKNOWN, unit.keeper.status().where);
    }

    @Test public void homeOnly_theNameHidden_thenWifiReallyGone_closedAfterTheGrace() {
        unit.value = 1;
        start();
        unit.network = "";
        unit.keeper.onNetworkChanged();
        unit.pass(10 * 60_000);
        unit.network = null;                    // ConnectivityManager: no Wi-Fi network any more
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.NOT_KNOWN, unit.keeper.status().where);
        unit.pass(AdbKeeper.GRACE_MS - 1);
        assertEquals(1, unit.value);
        unit.pass(1 + AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        assertEquals(List.of("adb_enabled=0"), unit.writes);
        assertTrue(unit.logged("not on the home Wi-Fi \"HomeWiFi\" for 60 s (not connected): ADB is closed"));
    }

    @Test public void homeOnly_theNameHidden_thenAnotherReadableName_closedAtOnce() {
        unit.value = 1;
        start();
        unit.network = "";
        unit.keeper.onNetworkChanged();
        unit.network = "Cafe Free WiFi";
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AWAY, unit.keeper.status().where);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        assertEquals("leaving is not a fight", 0, unit.keeper.status().sinceStart);
    }

    @Test public void homeOnly_wifiGone_thenBackWithAHiddenName_theGraceStops_adbStaysOpen() {
        unit.value = 1;
        start();
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.pass(30_000);
        unit.network = "";                      // Wi-Fi back within the minute, name hidden
        unit.keeper.onNetworkChanged();
        unit.pass(2 * 60 * 60_000);
        assertEquals(1, unit.value);
        assertEquals(0, unit.puts);
    }

    @Test public void homeOnly_awayOnAnotherWifi_thenTheNameHidden_leftAsItIs_evenIfSwitchedOn() {
        unit.value = 1;
        start();
        unit.network = "cafe";
        unit.keeper.onNetworkChanged();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        unit.network = "";
        unit.keeper.onNetworkChanged();
        unit.carSets(1);                        // someone opens it: whether this is home is not known, so not undone
        unit.pass(60 * 60_000);
        assertEquals(1, unit.value);
        assertEquals(List.of("adb_enabled=0"), unit.writes);
    }

    @Test public void homeOnly_theNameHidden_thenReadableHomeAgain_onAgain() {
        unit.value = 0;
        unit.network = "";
        start();
        unit.pass(60 * 60_000);
        unit.network = "HomeWiFi";                // background location given (or the screen in front)
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AT_HOME, unit.keeper.status().where);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
    }

    @Test public void homeOnly_startedWithNoWifi_leftAsItIs_untilItIsClear() {
        unit.network = null;                    // a head-unit start: Wi-Fi not connected yet, adb_enabled 0
        start();
        unit.pass(20_000);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.LEAVING, unit.keeper.status().state);
        unit.network = "HomeWiFi";                // home Wi-Fi connects
        unit.keeper.onNetworkChanged();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        assertEquals(1, unit.puts);
    }

    @Test public void homeOnly_startedAwayWithNoWifi_alreadyOff_nothingWritten() {
        unit.network = null;
        start();
        unit.pass(60 * 60_000);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.AWAY, unit.keeper.status().where);
        assertEquals(AdbKeeper.CLOSED, unit.keeper.status().state);
    }

    @Test public void homeOnly_theHomeNameIsChanged_countsAsAnotherNetwork() {
        unit.value = 1;
        start();
        AdbKeeper.Config c = TestHome.adb();
        c.home.home = "nosuchnet";
        unit.keeper.setConfig(c);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        AdbKeeper.Config back = TestHome.adb();
        unit.keeper.setConfig(back);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        assertEquals(0, unit.keeper.status().sinceStart);
    }

    @Test public void off_nothingIsWritten_whateverTheNetworkDoes() {
        config.mode = AdbKeeper.MODE_OFF;
        unit.value = 1;
        start();
        unit.network = "cafe";
        unit.keeper.onNetworkChanged();
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.carSets(0);
        unit.pass(60 * 60_000);
        assertEquals(0, unit.puts);
        assertTrue(unit.idle());
        assertEquals(AdbKeeper.NOT_USED, unit.keeper.status().where);
    }

    @Test public void always_doesNotCareAboutTheNetwork() {
        config.mode = AdbKeeper.ALWAYS;
        unit.network = "cafe";
        start();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        unit.network = null;
        unit.keeper.onNetworkChanged();
        unit.pass(60 * 60_000);
        assertEquals(1, unit.puts);
        assertEquals(AdbKeeper.NOT_USED, unit.keeper.status().where);
    }

    // ---- home is not the name alone

    @Test public void homeOnly_anOpenHotspotWithTheHomeName_isNotHome_adbClosedAtOnce() {
        unit.value = 1;
        start();
        unit.security = HomeCheck.OPEN;        // someone's open hotspot called "HomeWiFi"
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AWAY, unit.keeper.status().where);
        assertTrue(unit.logged("name: yes; password: NO (an open network): not home, whatever its name: ADB is closed"));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
    }

    @Test public void homeOnly_anOweNetworkWithTheHomeName_isNotHome() {
        unit.security = HomeCheck.OWE;
        start();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.puts);
        assertEquals(AdbKeeper.AWAY, unit.keeper.status().where);
        assertTrue(unit.logged("OWE: encrypted, but no password"));
    }

    @Test public void homeOnly_enterpriseOrWpa3WithTheHomeName_isHome() {
        unit.value = 1;
        unit.security = HomeCheck.EAP;
        start();
        assertEquals(AdbKeeper.AT_HOME, unit.keeper.status().where);
        unit.security = HomeCheck.SAE;
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AT_HOME, unit.keeper.status().where);
        unit.pass(60 * 60_000);
        assertEquals(0, unit.puts);
    }

    @Test public void homeOnly_theProtectionIsNotKnownYet_aScanIsAskedFor_andItWaits() {
        unit.security = null;                   // no scan result for this name yet
        start();
        assertEquals(1, unit.scans);
        assertEquals("0.4.0: unknown (0.3.0: leaving)", AdbKeeper.UNKNOWN, unit.keeper.status().where);
        assertTrue(unit.logged("password: not known yet"));
        unit.pass(10_000);
        unit.security = HomeCheck.SAE;           // the scan came: WPA3
        unit.keeper.onNetworkChanged();
        assertEquals(AdbKeeper.AT_HOME, unit.keeper.status().where);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
    }

    @Test public void homeOnly_theCheckIsLogged_withWhatPassed() {
        unit.value = 1;
        start();
        assertTrue(unit.logged("on the home Wi-Fi \"HomeWiFi\" (connected to \"HomeWiFi\": name: yes; password: yes (WPA-PSK))"));
    }

    /** 0.10.0: a new install, no home Wi-Fi written in: ADB that somebody else opened stays open, wherever the car is. */
    @Test public void noHomeSet_adbIsLeftAsItIs() {
        for (String network : new String[] { "SomeWiFi", "", null }) {
            unit = new Unit();
            config = TestHome.adb();
            config.mode = AdbKeeper.HOME_ONLY;
            config.home.home = "";
            saved = new AdbKeeper.Saved();
            unit.network = network;
            unit.value = 1;
            start();
            unit.pass(30 * 60_000);
            assertEquals("on " + network, 1, unit.value);
            assertEquals("on " + network, 0, unit.puts);
        }
    }
}

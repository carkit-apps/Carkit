package dev.ex5.carkit.v05;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import dev.ex5.carkit.aa.AaRules;

/** "Android Auto and the home Wi-Fi" around use_for_projection (0.5.0), against a pretend car. */
public class AaRulesTest {
    static final double HOME_LAT = 52.0, HOME_LON = 4.0;
    static final double AWAY_LAT = 52.05, AWAY_LON = 4.0;      // about 5.6 km north

    static final class Car implements AaRules.Host {
        long now = 1_800_000_000_000L;
        int flag = 1;
        boolean hotspot, homeWifi;
        Boolean phone = Boolean.TRUE;
        boolean startAaWorks, startAaSilent;
        Boolean session;
        final List<String> writes = new ArrayList<>(), asks = new ArrayList<>(), wifi = new ArrayList<>(), log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        AaRules rules;

        @Override public long now() { return now; }
        @Override public void toWifi(String why) { wifi.add(why); flag = 0; hotspot = false; }
        @Override public boolean homeWifi() { return homeWifi; }
        @Override public void later(String t, long ms) { timers.put(t, now + ms); }
        @Override public void cancel(String t) { timers.remove(t); }
        @Override public void log(String line) { log.add(line); }
        @Override public void saveHome(double lat, double lon, String by, float accuracy) { homes.add(String.format(java.util.Locale.US, "%.5f,%.5f %s %.0f", lat, lon, by, accuracy)); }
        final List<String> homes = new ArrayList<>();
        @Override public void savePosition(double lat, double lon, long at) { }
        @Override public int flag() { return flag; }
        @Override public void writeFlag(int v, String why) { writes.add(v + ": " + why); flag = v; }
        @Override public boolean hotspotOn() { return hotspot; }
        @Override public Boolean phoneConnected() { return phone; }
        @Override public void startAa(String why, String on) { asks.add(why); askedOn = on; if (startAaSilent) return; if (startAaWorks) { hotspot = true; rules.onRadio(AaRules.RADIO_AA); } else rules.aaStartFailed(why, "no phone connected by Bluetooth"); }
        @Override public Boolean aaSession() { return session; }
        int dialed;
        String dialSays = "no answer from the paired phone";
        String askedOn = "", wanted = "MINE", connected = "MINE";       // (which one counts while phone is true)
        boolean iphone, cable;
        int swaps;
        @Override public Boolean projecting() { return session; }
        @Override public boolean projectingByCable() { return cable; }
        @Override public String wantedPhone() { return wanted; }
        @Override public String connectedPhone() { return Boolean.TRUE.equals(phone) ? connected : ""; }
        @Override public boolean iphone(String address) { return iphone; }
        @Override public void dialPhone(String address, boolean swap) {
            assertEquals("never another phone", wanted, address);
            dialed++;
            if (swap) swaps++;
            if (swap && !dialSays.startsWith("in a call")) { phone = false; rules.onPhone(false); }
            if (dialSays.isEmpty()) { phone = true; connected = address; }
            rules.onDialed(dialSays);
            if (Boolean.TRUE.equals(phone)) rules.onPhone(true);
        }

        void pass(long ms) {
            long end = now + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                now = timers.remove(next);
                rules.onTimer(next);
            }
            now = end;
        }
        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    Car car;
    AaRules.Config config;

    @Before public void setUp() {
        car = new Car();
        config = new AaRules.Config();
        config.homeLat = HOME_LAT;
        config.homeLon = HOME_LON;
        config.homeBy = "card";
    }

    void start(double lat, double lon) {
        car.rules = new AaRules(car, config);
        car.rules.start(lat, lon, car.now - 3_600_000);
    }

    // ---- driving off with no phone connected (0.11.2)

    @Test public void drivingWithNoPhone_carAskedToConnectIt_thenAndroidAuto() {
        car.phone = false;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.pass(600_000);
        assertEquals("not while parked", 0, car.dialed);
        car.rules.onGear("R");
        car.dialSays = "";
        car.pass(1_000);
        car.rules.onGear("D");
        car.pass(1_000);
        assertEquals("2 s after leaving P", 1, car.dialed);
        car.startAaWorks = true;
        car.pass(AaRules.WATCH_MS);
        assertTrue(car.hotspot);
        car.pass(600_000);
        assertEquals(1, car.dialed);
    }

    @Test public void noPhoneInTheCar_calledTheWholeDrive_notWhenParked() {
        car.phone = false;
        config.on = false;                          // (also with the home Wi-Fi rule off)
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(2_000 + 30_000 + 60_000);
        assertEquals(3, car.dialed);
        car.pass(10 * AaRules.EVERY_MS);
        assertEquals("then every 2 minutes", 13, car.dialed);
        car.rules.onGear("P");
        car.pass(3_600_000);
        assertEquals("parked: no more", 13, car.dialed);
        car.rules.onGear("D");
        car.pass(2_000);
        assertEquals("a new drive", 14, car.dialed);
    }

    // ---- only this driver's phone (0.11.4)

    @Test public void theCarTookTheOtherPhoneWhenItWoke_swappedOnce_thenLeft() {
        car.phone = false;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.dialSays = "";
        car.phone = true; car.connected = "OTHER";
        car.rules.onPhone(true);
        car.pass(3_000);
        assertEquals(1, car.swaps);
        assertEquals("MINE", car.connected);
        car.connected = "OTHER";                    // chosen by hand
        car.rules.onPhone(true);
        car.rules.onGear("D");
        car.pass(600_000);
        assertEquals("it stays", 1, car.dialed);
        car.rules.onGear("P");
        car.rules.onScreen(false);
        car.rules.beforeNextDrive("the screen went off", false);
        car.rules.onScreen(true);
        car.pass(3_000);
        assertEquals("the car was off: corrected again", 2, car.swaps);
    }

    @Test public void myPhoneWasThereFirst_anotherChosenByHand_stays() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.connected = "OTHER";
        car.rules.onPhone(true);
        car.pass(600_000);
        assertEquals(0, car.dialed);
    }

    @Test public void otherPhoneInACall_leftAlone_untilTheCallEnds() {
        car.connected = "OTHER";
        car.dialSays = "in a call";
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.pass(3_000);
        assertEquals(1, car.dialed);
        assertEquals("OTHER", car.connected);
        car.pass(50_000);
        assertEquals(1, car.dialed);
        car.dialSays = "";
        car.pass(20_000);
        assertEquals("MINE", car.connected);
    }

    @Test public void otherPhoneOnTheCable_leftAlone() {
        car.connected = "OTHER";
        car.cable = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(600_000);
        assertEquals(0, car.dialed);
    }

    @Test public void swapWithNoAnswer_calledAgainOnlyInTheDrive() {
        car.connected = "OTHER";
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.pass(600_000);
        assertEquals(1, car.swaps);
        assertEquals(1, car.dialed);
        car.rules.onGear("D");
        car.pass(2_000);
        assertEquals(2, car.dialed);
    }

    @Test public void noPhoneSetForTheDriver_nothingCalledOrDisconnected() {
        car.wanted = "";
        for (Boolean p : new Boolean[] { true, false }) {
            car.phone = p;
            car.connected = "OTHER";
            start(AWAY_LAT, AWAY_LON);
            car.rules.onGear("P");
            car.rules.onGear("D");
            car.pass(3_600_000);
            assertEquals(0, car.dialed);
        }
    }

    @Test public void anotherDriverChosen_customProfilesHandsOver_CarkitOnlyAfterwards() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onPhone(true);
        car.wanted = "HERS";
        car.dialSays = "";
        car.rules.onWantedPhone();
        car.pass(AaRules.HANDOVER_MS - 1_000);
        assertEquals("Custom Profiles' turn", 0, car.dialed);
        car.pass(2_000);
        assertEquals(1, car.swaps);
        assertEquals("HERS", car.connected);
    }

    @Test public void anotherDriverChosen_customProfilesDidIt_nothingToDo() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.wanted = "HERS";
        car.rules.onWantedPhone();
        car.connected = "HERS";
        car.rules.onPhone(true);
        car.rules.onGear("D");
        car.pass(600_000);
        assertEquals(0, car.dialed);
    }

    @Test public void useAndroidAutoOff_nothingStartedNothingCalled() {
        config.use = false;
        for (Boolean p : new Boolean[] { true, false }) {
            car.phone = p;
            start(HOME_LAT, HOME_LON);
            car.hotspot = true;
            car.rules.onGear("P");
            car.rules.onRadio(AaRules.RADIO_WIFI);
            car.hotspot = false;
            car.rules.onGear("D");
            car.pass(3_600_000);
            car.rules.startNow("test");
            car.pass(600_000);
        }
        assertTrue(car.asks.isEmpty());
        assertEquals(0, car.dialed);
    }

    @Test public void switchedOffInTheDrive_stops_onAgain_goesOn() {
        car.phone = false;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(3_000);
        AaRules.Config off = new AaRules.Config();
        off.use = false;
        car.rules.setConfig(off);
        car.pass(3_600_000);
        assertEquals(1, car.dialed);
        car.rules.setConfig(new AaRules.Config());
        car.pass(60_000);
        assertEquals(2, car.dialed);
    }

    @Test public void iphone_androidAutoNeverStarted() {
        car.iphone = true;
        car.session = false;
        start(HOME_LAT, HOME_LON);                  // at home on Wi-Fi, then away
        car.hotspot = true;
        car.rules.onGear("P");
        car.hotspot = false;
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.onGear("D");
        car.pass(600_000);
        car.hotspot = true;
        car.rules.onRadio(AaRules.RADIO_AA);
        car.pass(600_000);
        assertTrue(car.asks.isEmpty());
        assertEquals("the setting is still put back for the car's own hotspot", 1, car.flag);
    }

    // ---- Android Auto stops running although phone and hotspot are there (0.11.4)

    @Test public void sessionGone_startedAgain_atMostThreeTimes() {
        car.hotspot = true; car.session = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(600_000);
        assertTrue(car.asks.isEmpty());
        car.session = false;
        car.pass(AaRules.SESSION_MS);
        assertTrue("it may be coming back by itself", car.asks.isEmpty());
        car.pass(AaRules.SESSION_MS);
        assertEquals(1, car.asks.size());
        assertEquals("MINE", car.askedOn);
        car.pass(3_600_000);
        assertEquals(3, car.asks.size());
        car.session = true;
        car.pass(300_000);
        car.session = false;
        car.pass(90_000);
        assertEquals("it ran in between: a new loss", 4, car.asks.size());
    }

    @Test public void sessionGone_whenParkedOrStopped_leftAlone() {
        car.hotspot = true; car.session = false;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("P");
        car.pass(600_000);
        car.rules.onGear("D");
        car.rules.stopNow("the card");
        car.pass(600_000);
        assertTrue(car.asks.isEmpty());
    }

    @Test public void phoneConnected_orNotKnown_notDialed() {
        for (Boolean p : new Boolean[] { Boolean.TRUE, null }) {
            car.phone = p;
            start(AWAY_LAT, AWAY_LON);
            car.rules.onGear("P");
            car.rules.onGear("D");
            car.pass(600_000);
            assertEquals(0, car.dialed);
        }
    }

    @Test public void phoneConnectsByItselfBeforeTheFirstTry_notDialed() {
        car.phone = false;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("D");
        car.pass(1_000);
        car.phone = true;
        car.rules.onPhone(true);
        car.pass(600_000);
        assertEquals(0, car.dialed);
    }

    /** The car can have its hotspot up for a whole drive with no phone connected. */
    @Test public void hotspotUpWithNoPhone_carAskedToConnectIt() {
        car.phone = false;
        car.hotspot = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("P");
        car.pass(2_000_000);
        car.dialSays = "";
        car.rules.onGear("R");
        car.pass(3_000);
        assertEquals(1, car.dialed);
        assertTrue("the car starts Android Auto itself then", car.asks.isEmpty());
    }

    @Test public void androidAutoRunning_orSwitchedOff_notDialed() {
        car.phone = false;
        car.session = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(600_000);
        assertEquals("a session is up", 0, car.dialed);
        car.session = false;
        config.callPhone = false;
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(600_000);
        assertEquals("the switch is off", 0, car.dialed);
    }

    @Test public void switchedOffWhileWaiting_noMoreCalls() {
        car.phone = false;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(3_000);
        assertEquals(1, car.dialed);
        AaRules.Config off = new AaRules.Config();
        off.callPhone = false;
        car.rules.setConfig(off);
        car.pass(600_000);
        assertEquals(1, car.dialed);
    }

    /** The car itself calls a lost phone back for 20 minutes. */
    @Test public void phoneLostInTheDrive_theCarFirst_thenCarkit() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.rules.onPhone(true);
        car.phone = false;
        car.rules.onPhone(false);
        car.rules.onScreen(false);
        car.rules.onScreen(true);
        car.pass(AaRules.CAR_CALLS_MS - 1_000);
        assertEquals(0, car.dialed);
        car.pass(2_000);
        assertEquals(1, car.dialed);
        car.pass(AaRules.EVERY_MS);
        assertEquals(2, car.dialed);
    }

    @Test public void noAnswer_thenThePhoneCallsTheCar_androidAuto() {
        car.phone = false;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(90_000);
        assertTrue(car.dialed > 1);
        assertTrue(car.asks.isEmpty());
        car.phone = true;                           // its Bluetooth is switched on in the drive
        car.startAaWorks = true;
        car.rules.onPhone(true);
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
        assertTrue(car.hotspot);
    }

    // ---- "Stop Android Auto" (0.11.3)

    @Test public void stop_staysOff_untilTheCarWasOff() {
        car.hotspot = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.rules.stopNow("the card");
        assertEquals(1, car.wifi.size());
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.pass(600_000);
        car.rules.onFix(AWAY_LAT + 0.01, AWAY_LON, 5, car.now, "gps");
        car.rules.onPhone(true);
        car.rules.onScreen(false);
        car.rules.beforeNextDrive("the screen went off", false);
        car.rules.onScreen(true);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(600_000);
        assertTrue("not started again", car.asks.isEmpty());
        assertEquals("the car must not start it either", 0, car.flag);
        assertFalse(car.rules.aaWantsRadio());
        car.rules.onGear("P");
        car.rules.onScreen(false);
        car.rules.beforeNextDrive("the screen went off", false);
        assertEquals("the next start brings it again", 1, car.flag);
        car.startAaWorks = true;
        car.rules.onScreen(true);
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
    }

    @Test public void stop_thenStartOnTheCard() {
        car.hotspot = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.stopNow("the card");
        car.rules.onRadio(AaRules.RADIO_WIFI);
        assertTrue(car.rules.status().stopped);
        car.startAaWorks = true;
        car.rules.startNow("the card");
        assertFalse(car.rules.status().stopped);
        assertEquals(1, car.flag);
        assertTrue(car.hotspot);
    }

    // ---- the setting for the next start

    @Test public void driverLeavesAtHome_ruleOn_setTo0_forAWiFiStart() {
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.rules.beforeNextDrive("the screen went off", false);
        assertEquals(0, car.flag);
        assertEquals(1, car.writes.size());
    }

    @Test public void driverLeavesAway_setTo1() {
        car.flag = 0;
        start(AWAY_LAT, AWAY_LON);                 // the start itself already puts it back
        assertEquals(1, car.flag);
        car.flag = 0;                              // the car's Wi-Fi switch during the stop
        car.rules.onGear("P");
        car.rules.beforeNextDrive("the screen went off", false);
        assertEquals(1, car.flag);
    }

    @Test public void ruleOff_alwaysWrites1_neverWrites0() {
        config.on = false;
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        assertEquals("a start found it at 0", 1, car.flag);
        car.flag = 0;
        car.rules.beforeNextDrive("shutdown", true);
        assertEquals(1, car.flag);
        for (String w : car.writes) assertTrue(w, w.startsWith("1"));
    }

    @Test public void unknownPosition_writes1() {
        car.flag = 0;
        start(Double.NaN, Double.NaN);
        assertEquals(1, car.flag);
        car.flag = 0;
        car.rules.beforeNextDrive("shutdown", true);
        assertEquals(1, car.flag);
    }

    @Test public void noHomeSet_writes1() {
        config.homeLat = Double.NaN;
        config.homeLon = Double.NaN;
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        assertEquals(1, car.flag);
    }

    @Test public void screenOffWhileDriving_notTheDriverLeaving_never0() {
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("D");
        car.rules.beforeNextDrive("the screen went off", false);
        assertEquals(1, car.flag);
    }

    @Test public void homeParkedStart_flag0_leftAt0_noWrite() {
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        assertEquals(0, car.flag);
        assertTrue(car.writes.isEmpty());
        assertTrue(car.logged("the home Wi-Fi joins by itself"));
    }

    // ---- leaving P

    @Test public void leavingP_atHomeOnWiFi_flag1_andTheHotspotAsked_asThePanelIconDoes() {
        car.flag = 0;
        car.startAaWorks = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        assertEquals(1, car.flag);
        assertEquals(1, car.asks.size());
        assertTrue(car.hotspot);
        car.pass(5 * 60_000);
        assertEquals("stops as soon as Android Auto is up", 1, car.asks.size());
    }

    @Test public void serviceCannot_threeTries_withBackoff_thenStops() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.rules.onGear("D");
        assertTrue(car.asks.isEmpty());
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
        car.pass(2 * AaRules.WATCH_MS - 1);
        assertEquals("the second try waits twice as long", 1, car.asks.size());
        car.pass(1);
        assertEquals(2, car.asks.size());
        car.pass(4 * AaRules.WATCH_MS);
        assertEquals(3, car.asks.size());
        car.pass(30 * 60_000);
        assertEquals("at most three", 3, car.asks.size());
        assertTrue(car.logged("the last try"));
    }

    @Test public void dimScreenStart_15Dec_flag1_noHotspot_startedAfter20s() {
        // use_for_projection 1, the session connected with the screen dim, usage mode 3 to 5 without 4
        car.startAaWorks = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("P");
        car.pass(AaRules.WATCH_MS);
        assertEquals("away from home, even in P", 1, car.asks.size());
        assertTrue(car.hotspot);
    }

    @Test public void flag0_awayStart_setTo1_andStarted() {
        car.flag = 0;
        car.startAaWorks = true;
        start(AWAY_LAT, AWAY_LON);
        assertEquals(1, car.flag);
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
    }

    @Test public void noPhone_nothingAsked_thenThePhoneConnects_started() {
        car.phone = Boolean.FALSE;
        car.startAaWorks = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onGear("D");
        car.pass(5 * AaRules.WATCH_MS);
        assertTrue(car.asks.isEmpty());
        car.phone = Boolean.TRUE;
        car.rules.onPhone(true);
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
    }

    @Test public void screenOff_nothingAsked() {
        start(AWAY_LAT, AWAY_LON);
        car.rules.onScreen(false);
        car.rules.onGear("D");
        car.pass(5 * AaRules.WATCH_MS);
        assertTrue(car.asks.isEmpty());
        car.rules.onScreen(true);
        car.pass(AaRules.WATCH_MS);
        assertEquals(1, car.asks.size());
    }

    @Test public void atHomeInP_ruleOn_notStarted() {
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.pass(10 * AaRules.WATCH_MS);
        assertTrue(car.asks.isEmpty());
    }

    @Test public void normalStart_hotspotUp_nothingDone() {
        car.hotspot = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("P");
        car.rules.onGear("D");
        car.pass(5 * 60_000);
        assertTrue(car.writes.isEmpty());
        assertTrue(car.asks.isEmpty());
    }

    // ---- the rules on top

    @Test public void homeStartInP_withTheHotspotUp_radioToWiFi() {
        car.hotspot = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        assertEquals(1, car.wifi.size());
        assertEquals(0, car.flag);           // the service's own write (message 101)
    }

    @Test public void parkingAtHome_afterBeingAway_radioToWiFi_afterTheDelay() {
        car.hotspot = true;
        start(AWAY_LAT, AWAY_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.onGear("D");
        car.rules.onFix(AWAY_LAT, AWAY_LON, 5, car.now, "gps");
        car.rules.onFix(HOME_LAT, HOME_LON, 5, car.now, "gps");
        car.rules.onGear("P");
        car.pass(config.parkDelayMs - 1);
        assertTrue(car.wifi.isEmpty());
        car.pass(1);
        assertEquals(1, car.wifi.size());
    }

    @Test public void awayFix_flag0_putBackTo1() {
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.flag = 0;
        car.rules.onFix(AWAY_LAT, AWAY_LON, 5, car.now, "gps");
        assertEquals(1, car.flag);
    }

    @Test public void meters_haversine() {
        double d = AaRules.meters(HOME_LAT, HOME_LON, AWAY_LAT, AWAY_LON);
        assertTrue(String.valueOf(d), d > 5_500 && d < 5_600);
    }

    @Test public void status_reportsTheFlag() {
        car.flag = 0;
        start(HOME_LAT, HOME_LON);
        AaRules.Status s = car.rules.status();
        assertEquals(0, s.flag);
        assertEquals(0, s.nextFlag);
    }

    // ---- the card's "Start Android Auto" and "Wi-Fi now" (0.5.0)

    @Test public void startButton_fromWifi_switching_waitingForThePhone_running() {
        car.flag = 0;
        car.startAaWorks = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.onGear("P");
        car.rules.startNow("the card");
        assertEquals("use_for_projection set to 1 first", 1, car.flag);
        assertEquals(1, car.asks.size());
        assertTrue(car.logged("button: Switching to Android Auto"));
        assertTrue(car.logged("the radio is on Wi-Fi: the projection service switches it over"));
        AaRules.Status st = car.rules.status();
        assertEquals(AaRules.B_WAITING_PHONE, st.button);
        assertEquals("Waiting for the phone…", st.buttonText);
        car.pass(2 * AaRules.POLL_MS);
        assertEquals(AaRules.B_WAITING_PHONE, car.rules.status().button);
        car.session = Boolean.TRUE;
        car.pass(AaRules.POLL_MS);
        assertEquals(AaRules.B_RUNNING, car.rules.status().button);
        assertEquals("Android Auto running", car.rules.status().buttonText);
        car.pass(10 * 60_000);
        assertEquals("stays running", AaRules.B_RUNNING, car.rules.status().button);
    }

    @Test public void startButton_theServiceCannot_failedWithTheReason() {
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.startNow("the card");
        AaRules.Status st = car.rules.status();
        assertEquals(AaRules.B_FAILED, st.button);
        assertEquals("Android Auto could not be started: no phone connected by Bluetooth", st.buttonText);
    }

    @Test public void startButton_noHotspotIn30s_failed() {
        car.startAaSilent = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.startNow("the card");
        assertEquals(AaRules.B_SWITCHING, car.rules.status().button);
        car.pass(AaRules.HOTSPOT_MS);
        assertEquals(AaRules.B_FAILED, car.rules.status().button);
        assertTrue(car.rules.status().buttonText.startsWith("The hotspot did not come up"));
    }

    @Test public void startButton_hotspotButNoPhoneIn90s_failed() {
        car.startAaWorks = true;
        car.session = Boolean.FALSE;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.startNow("the card");
        car.pass(AaRules.PHONE_MS);
        assertEquals(AaRules.B_FAILED, car.rules.status().button);
        assertTrue(car.rules.status().buttonText.startsWith("The hotspot is up, but no phone connected"));
    }

    @Test public void startButton_doesNotCountAsAnAutomaticTry_andIgnoresTheScreenAndPhoneGates() {
        car.phone = Boolean.FALSE;
        car.startAaWorks = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onScreen(false);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.startNow("the card");
        assertEquals(1, car.asks.size());
        assertEquals(0, car.rules.status().tries);
    }

    @Test public void wifiButton_throughTheProjectionService_thenOnWifi() {
        car.hotspot = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.wifiNow("the card");
        assertEquals("asked through the projection service (its message 101), not setWifiEnabled", 1, car.wifi.size());
        assertEquals(AaRules.B_TO_WIFI, car.rules.status().button);
        assertEquals("Switching to Wi-Fi…", car.rules.status().buttonText);
        car.rules.onRadio(AaRules.RADIO_WIFI);
        assertEquals(AaRules.B_ON_WIFI, car.rules.status().button);
        assertEquals("On Wi-Fi", car.rules.status().buttonText);
    }

    @Test public void wifiButton_noWifiIn30s_failed_andAlreadyOnWifi() {
        car.hotspot = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onRadio(AaRules.RADIO_AA);
        car.rules.wifiNow("the card");
        car.hotspot = true;                  // the pretend car's toWifi drops it; here it stays
        car.pass(AaRules.TO_WIFI_MS);
        assertEquals(AaRules.B_FAILED, car.rules.status().button);
        car.hotspot = false;
        car.rules.onRadio(AaRules.RADIO_WIFI);
        car.rules.wifiNow("the card");
        assertEquals("Already on Wi-Fi", car.rules.status().buttonText);
    }

    // ---- 0.5.1: "Start Android Auto" in P holds the radio for Android Auto (the home Wi-Fi rule leaves it alone)
    @Test public void startNowInP_aaWantsTheRadio_untilWifiNow() {
        config.on = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        org.junit.Assert.assertFalse(car.rules.aaWantsRadio());
        car.rules.startNow("test");
        org.junit.Assert.assertTrue(car.rules.aaWantsRadio());
        car.rules.wifiNow("test");
        org.junit.Assert.assertFalse(car.rules.aaWantsRadio());
    }

    @Test public void startNowInP_theHoldEndsAtTheNextStopInP() {
        config.on = true;
        start(HOME_LAT, HOME_LON);
        car.rules.onGear("P");
        car.rules.startNow("test");
        car.rules.onGear("D");
        org.junit.Assert.assertTrue(car.rules.aaWantsRadio());
        car.rules.onGear("P");
        org.junit.Assert.assertFalse(car.rules.aaWantsRadio());
    }

    // ------------------------------------------------------------------ 0.8.7: how accurate the learnt home is

    private void learning() {
        config.homeLat = config.homeLon = Double.NaN;
        config.homeBy = "";
        car.homeWifi = true;
        car.rules = new AaRules(car, config);
        car.rules.start(Double.NaN, Double.NaN, 0);
    }

    @Test public void a_learnt_home_keeps_its_accuracy_and_gets_surer() {
        learning();
        car.rules.onFix(HOME_LAT, HOME_LON, 60, car.now, "gps");
        assertTrue("worse than 50 m teaches nothing", car.homes.isEmpty());
        car.rules.onFix(HOME_LAT, HOME_LON, 30, car.now, "gps");
        assertEquals("[52.00000,4.00000 learnt 30]", car.homes.toString());
        car.rules.onFix(HOME_LAT, HOME_LON, 8, car.now, "gps");
        assertEquals("the same spot, better known", "52.00000,4.00000 learnt 8", car.homes.get(1));
        car.rules.onFix(HOME_LAT, HOME_LON, 8, car.now, "gps");
        assertEquals("nothing new, nothing written", 2, car.homes.size());
        car.rules.onFix(HOME_LAT + 0.0002, HOME_LON, 18, car.now, "gps");       // 22 m north: a fifth of the way
        assertEquals("52.00004,4.00000 learnt 10", car.homes.get(2));
    }

    @Test public void the_wifi_coming_after_a_rough_position_teaches_nothing() {
        learning();
        car.homeWifi = false;
        car.rules.onFix(HOME_LAT, HOME_LON, 300, car.now, "gps");
        car.homeWifi = true;
        car.rules.onHomeWifi(true);
        assertTrue(car.homes.toString(), car.homes.isEmpty());
        car.rules.onHomeWifi(false);
        car.rules.onFix(HOME_LAT, HOME_LON, 10, car.now, "gps");
        assertEquals("[52.00000,4.00000 learnt 10]", car.homes.toString());
    }
}

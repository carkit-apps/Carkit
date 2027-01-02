package dev.ex5.carkit.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbSettings;
import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.AmbientSettings;
import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeSettings;
import dev.ex5.carkit.night.NightModule;
import dev.ex5.carkit.night.NightSettings;
import dev.ex5.carkit.rescue.DealerModule;
import dev.ex5.carkit.rescue.DealerSettings;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiModule;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * Settings and status over ADB (the manifest lets only the shell and the system send to it):
 *
 *   am broadcast -n dev.ex5.carkit/.core.DebugReceiver -a dev.ex5.carkit.debug.STATUS
 *       answers with the status as JSON (the "data" of the broadcast's result)
 *   am broadcast -n dev.ex5.carkit/.core.DebugReceiver -a dev.ex5.carkit.debug.SET
 *       [--ez enabled true|false] [--ei limit 98] [--ei fullDays 30] [--ez fullNext true|false]
 *       [--ez chargeSendStop true|false]  really send the stop (false = the test mode: only logged)
 *       [--ei lastFullDaysAgo N] (tests only: -1 = never seen) [--ei baselineDaysAgo N] (tests only)
 *       [--es adbMode always|home|off] "Keep ADB open": always, only on the home Wi-Fi (the name of --es wifiHome), off
 *       [--ez adbCheck true]           look now and write what is found to the log
 *       [--ei adbMaxForTest N]         (tests only: it stops after N times instead of 10; 0 = back to 10)
 *       [--ei adbTestRescueSec N]      (tests only: after N s Wi-Fi is switched on and the mode set to "always", because
 *                                      Wi-Fi switched off closes ADB and with it the test's way back in)
 *       [--ei adbTestHomeBackSec N]    (tests only, with --es wifiHome: the home name before it is set back after N s,
 *                                      because "away" closes ADB and with it the test's way back in)
 *       [--ez ambientWindow true|false] [--ei ambientBeforeMin 0] [--ei ambientAfterMin 0] [--ez ambientHeadlamps true|false]
 *       [--es ambientPlace "52.37,4.90"]   the place typed in on the card ("" clears it)
 *       [--es ambientTestIn "set:-60,rise:25"]   (tests only) sunrises and sunsets in seconds from now, used instead of the sun
 *       [--es ambientTestAdd "set:40"]     (tests only) one more, in seconds from now, kept with the ones before
 *       [--ez ambientTestClear true]       (tests only) back to the sun
 *       [--ez nightOn true|false] [--ei nightDayOffsetMin 0] [--ei nightNightOffsetMin 0]
 *       [--ez wifiOn true|false] [--ez wifiAlways true|false] [--es wifiHome HomeWiFi]
 *       [--ez wifiRepairStuck true|false]  "Repair a stuck Wi-Fi connection" (on by default)
 *       [--ez homeAllowOpenForTest true|false]  (tests only: the emulator's network is open)
 *       [--ez dealerVisit true|false]  "ADB rescue": the USB socket to ADB cable mode (true) or back to USB sticks (false)
 *       [--ez dealerBack true]         the same as the "Back to USB sticks" button
 *       [--ez haOn true|false]         the Home Assistant bridge (off by default)
 *       [--es haHost 192.168.1.10] [--ei haPort 1883] [--ez haTls true|false] [--es haUser carkit] [--es haPass ...]
 *       [--es haPrefix carkit/ex5] [--es haDiscovery homeassistant] [--es haName "Geely EX5"] ("" = the car's model name) [--es haCaB64 <base64 of the PEM>] ("" clears it)
 *                                      a password given this way stays in the shell's history: the card is the better way
 *       [--ez haAway true|false] [--es haAwayUrl https://...]   0.13.0: "Also away from home" and the webhook's address (a secret: as haPass; "" clears it)
 *       [--ez haTestCrash true]        (tests only) the bridge's process crashes on purpose
 *       [--ez haTlsTest true] [--ez haTlsUseName true] [--ez haTlsTrust true]   0.8.7: "Test again", "Use <name>", "Trust it";
 *       [--es haPin none] with one of the others: the certificate trusted by hand is forgotten
 *       [--es haSensorOff "key,key"] [--es haSensorOn "key,key"]   Home Assistant entities off / on (HaSettings.sensorKeys)
 *   0.5.0:
 *       [--es adbMode request]         "ADB on request" (also always|home|off)
 *       [--ez adbRequestAnyWifi true|false] [--ei adbWindowMin 30]
 *       [--ei adbWindow N]             open the window for N minutes now (0 = close), as the card's button
 *       [--ez adbNewSecret true]       a new secret (the laptop must fetch it again)
 *       [--ez adbTestLoopback true|false]   (tests only) the request port also on 127.0.0.1, and with no Wi-Fi
 *       [--ez adbTestFresh true]       (tests only) the "adb" prefs as a fresh install has them
 *       [--ez adbTestPretend040 true]  (tests only) the prefs as an upgrade from 0.4.0 with mode "home" would leave them
 *       [--ez aaRule true|false] [--ei aaParkDelaySec 10] [--ei aaRadiusM 150] [--ei aaJoinTimeoutSec 30]
 *       [--es aaHome "52.1,4.3"] ("" forgets it) [--ez aaHomeHere true] [--ez aaToWifi true] [--ez aaToAa true] [--ez stopAa true] [--ez aaCallPhone true|false] [--ez useAa true|false] [--ez dialPhone true [--ez swap true]]
 *   0.6.0, the Loudspeaker:
 *       [--ez speakerTalk true|false]  Talk on / off, as the button (only while the car stands still; the microphone
 *                                      may be refused while no screen of Carkit is in front)
 *       [--ei speakerVolume 0..300] [--ei speakerMaxSec 30..300] [--ei speakerBoostDb 0..30] [--ei speakerBufferMs 40..500]
 *       [--es speakerSource mic|voice_communication|voice_recognition|camcorder|unprocessed] [--es speakerInput "type:address:name"] ("" = Android's choice)
 *       [--ez speakerStopAvas true|false]  pause AVAS while talking (default true; false = test whether both can play)
 *       [--ez speakerEcho true|false]  0.6.8: cancel the outside speaker's echo in the microphone (default true)
 *       0.11.0: [--es speakerWhat mic|car|both] [--ei speakerStopKmh 0..130 (0 = standing still)] [--ei speakerMusicVolume 0..100]
 *       [--ei speakerInsideVolume 0..100] [--ez speakerInStep true|false] [--ei speakerTrimMs -200..200]; the car's sound
 *       itself only starts with the button on the page (Android asks there)
 *       [--ez speakerCheck true]       look what the cluster has (changes nothing there), into the log
 *       [--ez speakerRestore true]     "Give AVAS back now"
 *       [--ez speakerMeasure true] [--ei speakerMeasureLevel 100..6000]   0.8.x: measure the echo's way back (a quiet sweep
 *                                      outside, about 5 s; the result in the log and in files/speaker)
 *       [--es speakerTestSound /data/local/tmp/sound.sh]   (tests only: instead of the car's sound)
 *       [--es speakerTestHost "127.0.0.1:2222"]   (tests only: a pretend cluster; "" = 198.18.44.2:22)
 *   0.6.1:
 *       [--ez chargeStopNow true]      "Stop charging" now, as the desktop shortcut (only when plugged in and charging)
 *       [--ez chargeResume true]       "Resume charging" (only after a stop by hand, still plugged in; sends the AC switch = 1; works on the car)
 *       [--ez chargeToggle true]       the desktop icon: resume after a stop by hand, else stop
 *   0.7.4:
 *       [--ez chargeButton true]       the charging button, as tapped: acts on the state read now
 *       [--ez noticeOn true|false]     "Charging icon in the top bar" (the charging notification; on by default)
 *       [--es buttonShow charging|stopped|charged|idle|unplugged|unknown|nopower|car]   (tests: what the button and the
 *                                      notification show, display only, nothing is sent to the car; car = the car's state again)
 *       [--ez doorOn true|false] [--ei doorMask 1] (1 driver, 2 front passenger, 4 rear left, 8 rear right, 16 boot) [--ef doorGainPct 1.0]
 *       [--ez unlockOn true|false]     "Press unlock twice on the key" (0.6.1 "Unlock again to stop charging"; on by default)
 *       [--es unlockMarkerA <regex>] [--es unlockMarkerB <regex>] [--es unlockTick <regex>]   ("" = the default)
 *       [--el unlockPairMs 2000] [--el unlockDebounceMs 1500] (-1 = the default)
 *       [--el unlockWindowMs 10000]   0.8.0: the second press must come within this (3000..20000; -1 = the default)
 *       [--ei unlockLockStsUnlocked N] the LockSts value meaning unlocked (-1 = the default, 1 as on the EX5)
 *   0.6.6:
 *       [--ez aaUnlock true|false]     "Android Auto: passenger can type while driving" (off by default)
 *       [--ez aaUnlockConfirmed true]  with aaUnlock: as the screen's "yes": Android Auto restarts at once, also during a session
 *       [--ez aaUnlockTryAgain true]   try again now after failures (forgets the waiting; not needed: it never stops trying)
 *       [--es aaUnlockTestAdb "10.0.2.2:5625"]   (tests only: the adbd to use; "" = 127.0.0.1:<adbd's port>, lent when needed)
 *       [--es aaUnlockTestScriptB64 <base64>]    (tests only: a script for a stand-in app instead of the receiver's; "" = the app's)
 *       [--ei aaUnlockTestBackoffDiv 30]          (tests only: the waits after failures divided by this; 1 = as on the car)
 *   0.6.7 - 0.6.9:
 *       [--ez tripOn true|false]       "New trip each time you drive"
 *       [--ei tripOffMinSec 60]        the shortest switch-off that counts (-1 = the default, 60 s)
 *       [--ez tripNow true]            "New trip now", as the card's button (whenever the car is on)
 *       [--ei tripTestLastAliveAgoSec N]    (tests only, with the app stopped: as if the head unit had been off for N s)
 *   0.8.0, "Keep the car awake at home" (off by default; 0.8.5: by the usage-mode request):
 *       [--ez awakeOn true|false] [--es awakeMode plugged|always] [--ei awakeFloor 50] (20..90) [--ei awakeCapH 2] (1..72)
 *       [--es awakeTestCamping <regex>]   (tests only) the activity record that counts as the car's Camping mode
 *                                      ("" = the car's own, com.flyme.auto.scenedirector/....camping.*CampingActivity)
 *       [--ez awakeLookNow true]       the Camping check once, its answer in the log (read only; nothing written)
 *       [--ez awakeTestClimateNotBeforeOff true]   (tests only, 0.8.7) the climate Carkit switched off is not switched on
 *                                      right before Carkit's power-off, only when somebody comes back; false = as built
 *       [--es awakeTestHome yes|no|""]   (tests only) stands in for the home check (an emulator that cannot join its
 *                                      Wi-Fi); "" = the real check
 *       [--ei awakeTestLegacy 3]       (tests only) pretend 0.8.0-0.8.4 left Parking Comfort held (headlamp value owed; -1 none);
 *                                      read at the service's next start (0.8.5)
 *   0.9.0, Comfort (all off by default; NOT yet tried on the car):
 *       [--ez coolOn true|false] [--ei coolStart 35] (28..45) [--ei coolStop 26] (20..27) [--ei coolMax 10] (3..30 min) [--ez coolRecirc true|false]
 *       [--ez massageDriver true|false] [--ez massagePassenger true|false] [--ei massageEvery 3] (trips, 1..10) [--ei massagePerDay 1] (1..5)
 *       [--ei massageStrength 1..3] [--ei massageProgramme 0..6]   both seats (0 = as set in the car)
 *       [--ez massageStopP true|false] [--ei massageStopAfter 0|5|10|15|20|30]   (min; 0 = the car decides)
 *       [--ez massageBelt true|false] [--ez massageWake true|false]   both seats: when driving off, when the car wakes up
 *       [--ez acceptForTest true]   (emulators only) the terms of ConsentActivity
 *       [--ez cpImport true]   "Import from Custom Profiles"; [--ez cpLook true] look at it again (status: "profiles")
 *       [--ei massageNow 1|4] [--ei massageStop 1|4]   "Start now" and "Stop" of the driver's (1) or the passenger's (4) seat
 */
public final class DebugReceiver extends BroadcastReceiver {
    public static final String ACTION_SET = "dev.ex5.carkit.debug.SET";
    public static final String ACTION_STATUS = "dev.ex5.carkit.debug.STATUS";

    @Override public void onReceive(Context context, Intent intent) {
        AppLog.init(context);
        if (ACTION_STATUS.equals(intent.getAction())) {
            CoreService s = CoreService.get();
            setResultCode(s != null ? 1 : 0);
            setResultData(s != null ? s.statusJson() : "{\"service\":false}");
            return;
        }
        if (!ACTION_SET.equals(intent.getAction())) return;
        // 0.10.1: the emulator tests' yes; anywhere else only a person can give it, on the screen
        if (intent.getBooleanExtra("acceptForTest", false) && ("ranchu".equals(android.os.Build.HARDWARE) || "goldfish".equals(android.os.Build.HARDWARE)))
            Consent.accept(context, "by a test, on an emulator");
        ChargeSettings settings = new ChargeSettings(context);
        if (intent.hasExtra("enabled")) settings.setEnabled(intent.getBooleanExtra("enabled", true));
        if (intent.hasExtra("limit")) settings.setLimitPct(intent.getIntExtra("limit", ChargeSettings.LIMIT_DEFAULT));
        if (intent.hasExtra("fullDays")) settings.setFullEveryDays(intent.getIntExtra("fullDays", ChargeSettings.FULL_DAYS_DEFAULT));
        if (intent.hasExtra("fullNext")) settings.setFullNext(intent.getBooleanExtra("fullNext", false));
        if (intent.hasExtra("chargeSendStop")) settings.setSendStop(intent.getBooleanExtra("chargeSendStop", false));
        if (intent.getBooleanExtra("chargeStopNow", false)) {
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_MANUAL_STOP).putExtra(ChargeLimitModule.EXTRA_WHO, "ADB (debug.SET chargeStopNow)"));
        }
        if (intent.getBooleanExtra("chargeResume", false)) {
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_RESUME).putExtra(ChargeLimitModule.EXTRA_WHO, "ADB (debug.SET chargeResume)"));
        }
        if (intent.getBooleanExtra("chargeToggle", false)) {
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_TOGGLE).putExtra(ChargeLimitModule.EXTRA_WHO, "ADB (debug.SET chargeToggle)"));
        }
        if (intent.getBooleanExtra("chargeButton", false)) {
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_BUTTON).putExtra(ChargeLimitModule.EXTRA_WHO, "ADB (debug.SET chargeButton)"));
        }
        if (intent.hasExtra("noticeOn")) {
            settings.setNoticeOn(intent.getBooleanExtra("noticeOn", true));
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("buttonShow")) {
            String st = intent.getStringExtra("buttonShow");
            CoreService.start(context, new Intent(ChargeLimitModule.ACTION_FORCE_SHOWN).putExtra(ChargeLimitModule.EXTRA_STATE, st == null ? "" : st));
        }
        if (intent.hasExtra("doorOn") || intent.hasExtra("doorMask") || intent.hasExtra("doorGainPct")) {
            dev.ex5.carkit.door.DoorSettings ds = new dev.ex5.carkit.door.DoorSettings(context);
            if (intent.hasExtra("doorOn")) ds.setOn(intent.getBooleanExtra("doorOn", false));
            if (intent.hasExtra("doorMask")) ds.setDoors(intent.getIntExtra("doorMask", dev.ex5.carkit.door.DoorRules.DOOR_DRIVER));
            if (intent.hasExtra("doorGainPct")) ds.setMinGainPct(intent.getFloatExtra("doorGainPct", dev.ex5.carkit.door.DoorRules.GAIN_DEFAULT));
            CoreService.start(context, new Intent(dev.ex5.carkit.door.DoorModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("unlockOn") || intent.hasExtra("unlockMarkerA") || intent.hasExtra("unlockMarkerB") || intent.hasExtra("unlockTick")
                || intent.hasExtra("unlockPairMs") || intent.hasExtra("unlockDebounceMs") || intent.hasExtra("unlockWindowMs") || intent.hasExtra("unlockLockStsUnlocked")) {
            dev.ex5.carkit.unlock.UnlockSettings u = new dev.ex5.carkit.unlock.UnlockSettings(context);
            if (intent.hasExtra("unlockOn")) u.setOn(intent.getBooleanExtra("unlockOn", true));
            if (intent.hasExtra("unlockMarkerA")) u.setMarkerA(intent.getStringExtra("unlockMarkerA"));
            if (intent.hasExtra("unlockMarkerB")) u.setMarkerB(intent.getStringExtra("unlockMarkerB"));
            if (intent.hasExtra("unlockTick")) u.setTick(intent.getStringExtra("unlockTick"));
            if (intent.hasExtra("unlockPairMs")) u.setPairMs(intent.getLongExtra("unlockPairMs", -1));
            if (intent.hasExtra("unlockDebounceMs")) u.setDebounceMs(intent.getLongExtra("unlockDebounceMs", -1));
            if (intent.hasExtra("unlockWindowMs")) u.setWindowMs(intent.getLongExtra("unlockWindowMs", -1));
            if (intent.hasExtra("unlockLockStsUnlocked")) u.setLockStsUnlocked(intent.getIntExtra("unlockLockStsUnlocked", -1));
            CoreService.start(context, new Intent(dev.ex5.carkit.unlock.UnlockModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("aaUnlock") || intent.hasExtra("aaUnlockTryAgain") || intent.hasExtra("aaUnlockConfirmed") || intent.hasExtra("aaUnlockTestAdb") || intent.hasExtra("aaUnlockTestScriptB64") || intent.hasExtra("aaUnlockTestBackoffDiv")) {
            dev.ex5.carkit.aaunlock.AaUnlockSettings au = new dev.ex5.carkit.aaunlock.AaUnlockSettings(context);
            if (intent.hasExtra("aaUnlockTestAdb")) au.setTest("testAdb", intent.getStringExtra("aaUnlockTestAdb"));
            if (intent.hasExtra("aaUnlockTestScriptB64")) au.setTest("testScriptB64", intent.getStringExtra("aaUnlockTestScriptB64"));
            if (intent.hasExtra("aaUnlockTestBackoffDiv")) au.setTestBackoffDiv(intent.getIntExtra("aaUnlockTestBackoffDiv", 1));
            if (intent.hasExtra("aaUnlock")) au.setOn(intent.getBooleanExtra("aaUnlock", false));
            CoreService.start(context, new Intent(dev.ex5.carkit.aaunlock.AaUnlockModule.ACTION_SETTINGS)
                    .putExtra(dev.ex5.carkit.aaunlock.AaUnlockModule.EXTRA_TRY_AGAIN, intent.getBooleanExtra("aaUnlockTryAgain", false))
                    .putExtra(dev.ex5.carkit.aaunlock.AaUnlockModule.EXTRA_CONFIRMED, intent.getBooleanExtra("aaUnlockConfirmed", false)));
        }
        // 0.6.7: "End a trip when the car turns off"
        if (intent.hasExtra("tripTestLastAliveAgoSec")) {
            new dev.ex5.carkit.trip.TripSettings(context).setLastAliveAgoForTest(intent.getIntExtra("tripTestLastAliveAgoSec", 0) * 1000L);
            AppLog.write("trip", "over ADB (tests only): the head unit's last sign of life set to " + intent.getIntExtra("tripTestLastAliveAgoSec", 0) + " s ago");
        }
        if (intent.hasExtra("tripOn") || intent.hasExtra("tripOffMinSec")) {
            dev.ex5.carkit.trip.TripSettings t = new dev.ex5.carkit.trip.TripSettings(context);
            if (intent.hasExtra("tripOffMinSec")) t.setOffMinSec(intent.getIntExtra("tripOffMinSec", -1));
            if (intent.hasExtra("tripOn")) t.setOn(intent.getBooleanExtra("tripOn", false));
            CoreService.start(context, new Intent(dev.ex5.carkit.trip.TripModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("tripResetProp") || intent.hasExtra("tripResetValue")) {      // 0.6.7's extras: gone, never the Tripmeter
            AppLog.write("trip", "over ADB: tripResetProp / tripResetValue REFUSED: since 0.6.9 Carkit writes only the auto-reset choice"
                    + " (0x214072a9), never TRIP_FUNC_RESET (0x212072a8, the Tripmeter)");
        }
        // 0.8.0: "Keep the car awake at home"
        if (intent.hasExtra("awakeOn") || intent.hasExtra("awakeMode") || intent.hasExtra("awakeFloor") || intent.hasExtra("awakeCapH") || intent.hasExtra("awakeTestCamping") || intent.hasExtra("awakeTestHome") || intent.hasExtra("awakeTestLegacy") || intent.hasExtra("awakeTestClimateNotBeforeOff")) {
            dev.ex5.carkit.awake.AwakeSettings a = new dev.ex5.carkit.awake.AwakeSettings(context);
            if (intent.hasExtra("awakeMode")) a.setMode(intent.getStringExtra("awakeMode"));
            if (intent.hasExtra("awakeFloor")) a.setFloor(intent.getIntExtra("awakeFloor", dev.ex5.carkit.awake.AwakeRules.FLOOR_DEFAULT));
            if (intent.hasExtra("awakeCapH")) a.setCap(intent.getIntExtra("awakeCapH", dev.ex5.carkit.awake.AwakeRules.CAP_DEFAULT_H));
            if (intent.hasExtra("awakeTestCamping")) {
                a.setTestCamping(intent.getStringExtra("awakeTestCamping"));
                AppLog.write("awake", "over ADB (tests only): the Camping check looks for \"" + a.testCamping() + "\"" + (a.testCamping().isEmpty() ? " (the car's own)" : ""));
            }
            if (intent.hasExtra("awakeTestLegacy")) {
                // tests only: as if 0.8.0 to 0.8.4 had left its Parking Comfort hold (read at the module's next start)
                a.setLegacyForTest(intent.getIntExtra("awakeTestLegacy", -1));
                AppLog.write("awake", "over ADB (tests only): an older Carkit's Parking Comfort hold is pretended (headlamp owed " + intent.getIntExtra("awakeTestLegacy", -1) + "); read at the next start of the service");
            }
            if (intent.hasExtra("awakeTestClimateNotBeforeOff")) {
                boolean out = intent.getBooleanExtra("awakeTestClimateNotBeforeOff", false);
                a.setTestClimateNotBeforeOff(out);
                AppLog.write("awake", "over ADB (tests only): the climate is " + (out ? "NOT " : "") + "switched back on right before Carkit's power-off");
            }
            if (intent.hasExtra("awakeTestHome")) {
                a.setTestHome(intent.getStringExtra("awakeTestHome"));
                AppLog.write("awake", "over ADB (tests only): at home is " + (a.testHome().isEmpty() ? "the real home check again" : "taken as \"" + a.testHome() + "\""));
            }
            if (intent.hasExtra("awakeOn")) a.setOn(intent.getBooleanExtra("awakeOn", false));
            CoreService.start(context, new Intent(dev.ex5.carkit.awake.AwakeModule.ACTION_SETTINGS));
        }
        // 0.9.0: Comfort
        boolean comfort = false;
        dev.ex5.carkit.comfort.ComfortSettings cs = new dev.ex5.carkit.comfort.ComfortSettings(context);
        if (intent.hasExtra("coolOn")) { cs.setCoolOn(intent.getBooleanExtra("coolOn", false)); comfort = true; }
        if (intent.hasExtra("coolStart")) { cs.setCoolStart(intent.getIntExtra("coolStart", dev.ex5.carkit.comfort.CoolRules.START_DEFAULT)); comfort = true; }
        if (intent.hasExtra("coolStop")) { cs.setCoolStop(intent.getIntExtra("coolStop", dev.ex5.carkit.comfort.CoolRules.STOP_DEFAULT)); comfort = true; }
        if (intent.hasExtra("coolMax")) { cs.setCoolMax(intent.getIntExtra("coolMax", dev.ex5.carkit.comfort.CoolRules.MAX_DEFAULT_MIN)); comfort = true; }
        if (intent.hasExtra("bluetoothOffWhenLeft")) {      // 0.12.0
            dev.ex5.carkit.bluetooth.BluetoothModule.setOn(context, intent.getBooleanExtra("bluetoothOffWhenLeft", false));
            CoreService.start(context, new Intent(dev.ex5.carkit.bluetooth.BluetoothModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("coolRecirc")) { cs.setCoolRecirculate(intent.getBooleanExtra("coolRecirc", false)); comfort = true; }
        // [LEAVE] if (intent.hasExtra("leaveOn")) { cs.setLeaveOn(intent.getBooleanExtra("leaveOn", false)); comfort = true; }
        if (intent.hasExtra("massageDriver")) { cs.setMassageOn(dev.ex5.carkit.comfort.Ids.DRIVER, intent.getBooleanExtra("massageDriver", false)); comfort = true; }
        if (intent.hasExtra("massagePassenger")) { cs.setMassageOn(dev.ex5.carkit.comfort.Ids.PASSENGER, intent.getBooleanExtra("massagePassenger", false)); comfort = true; }
        for (int seat : new int[] { dev.ex5.carkit.comfort.Ids.DRIVER, dev.ex5.carkit.comfort.Ids.PASSENGER }) {
            if (intent.hasExtra("massageBelt")) { cs.setMassageBelt(seat, intent.getBooleanExtra("massageBelt", true)); comfort = true; }
            if (intent.hasExtra("massageWake")) { cs.setMassageWake(seat, intent.getBooleanExtra("massageWake", false)); comfort = true; }
            if (intent.hasExtra("massageStrength")) { cs.setMassageStrength(seat, intent.getIntExtra("massageStrength", 1)); comfort = true; }
            if (intent.hasExtra("massageProgramme")) { cs.setMassageProgramme(seat, intent.getIntExtra("massageProgramme", 0)); comfort = true; }
        }
        if (intent.hasExtra("massageEvery")) { cs.setMassageEvery(intent.getIntExtra("massageEvery", dev.ex5.carkit.comfort.MassageRules.EVERY_DEFAULT)); comfort = true; }
        if (intent.hasExtra("massagePerDay")) { cs.setMassagePerDay(intent.getIntExtra("massagePerDay", dev.ex5.carkit.comfort.MassageRules.DAY_DEFAULT)); comfort = true; }
        if (intent.hasExtra("massageStopP")) { cs.setMassageStopInP(intent.getBooleanExtra("massageStopP", true)); comfort = true; }
        if (intent.hasExtra("massageStopAfter")) { cs.setMassageStopAfter(intent.getIntExtra("massageStopAfter", 0)); comfort = true; }
        if (intent.getBooleanExtra("cpImport", false)) {
            dev.ex5.carkit.profiles.CpState cp = dev.ex5.carkit.profiles.Profiles.cp();
            if (cp != null) { dev.ex5.carkit.profiles.CpImport.run(context, cp); comfort = true;
                CoreService.start(context, new Intent(AmbientModule.ACTION_SETTINGS)); CoreService.start(context, new Intent(NightModule.ACTION_SETTINGS)); }
        }
        if (comfort) CoreService.start(context, new Intent(dev.ex5.carkit.comfort.ComfortModule.ACTION_SETTINGS));
        if (intent.getBooleanExtra("cpLook", false)) CoreService.start(context, new Intent(dev.ex5.carkit.profiles.ProfilesModule.ACTION_LOOK));
        if (intent.hasExtra("massageNow")) CoreService.start(context, new Intent(dev.ex5.carkit.comfort.ComfortModule.ACTION_MASSAGE_START)
                .putExtra(dev.ex5.carkit.comfort.ComfortModule.EXTRA_SEAT, intent.getIntExtra("massageNow", 0)));
        if (intent.hasExtra("massageStop")) CoreService.start(context, new Intent(dev.ex5.carkit.comfort.ComfortModule.ACTION_MASSAGE_STOP)
                .putExtra(dev.ex5.carkit.comfort.ComfortModule.EXTRA_SEAT, intent.getIntExtra("massageStop", 0)));
        if (intent.getBooleanExtra("awakeLookNow", false)) CoreService.start(context, new Intent(dev.ex5.carkit.awake.AwakeModule.ACTION_LOOK));
        if (intent.getBooleanExtra("tripNow", false)) {
            CoreService.start(context, new Intent(dev.ex5.carkit.trip.TripModule.ACTION_NOW).putExtra(dev.ex5.carkit.trip.TripModule.EXTRA_WHO, "ADB (debug.SET tripNow)"));
        }
        boolean dates = intent.hasExtra("lastFullDaysAgo") || intent.hasExtra("baselineDaysAgo");
        if (dates) {
            long now = System.currentTimeMillis(), day = 86_400_000L;
            long baseline = settings.saved().baselineAt, lastFull = settings.saved().lastFullAt;
            if (intent.hasExtra("baselineDaysAgo")) baseline = now - intent.getIntExtra("baselineDaysAgo", 0) * day;
            if (intent.hasExtra("lastFullDaysAgo")) {
                int d = intent.getIntExtra("lastFullDaysAgo", -1);
                lastFull = d < 0 ? 0 : now - d * day;
            }
            settings.setDatesForTest(baseline, lastFull);
        }
        CoreService.start(context, new Intent(dates ? ChargeLimitModule.ACTION_TEST_DATES : ChargeLimitModule.ACTION_SETTINGS));
        // What home is (the name; it must have a password), shared by "Keep ADB open" and "Wi-Fi at home".
        WifiSettings ws = new WifiSettings(context);
        HomeCheck.Rules homeBefore = ws.homeRules();
        boolean homeChange = intent.hasExtra("wifiHome") || intent.hasExtra("homeAllowOpenForTest");
        if (intent.hasExtra("wifiHome")) ws.setHome(intent.getStringExtra("wifiHome"));
        if (intent.hasExtra("homeAllowOpenForTest")) ws.setAllowOpenForTest(intent.getBooleanExtra("homeAllowOpenForTest", false));
        if (intent.getBooleanExtra("adbTestFresh", false)) {
            new AdbSettings(context).pretendFreshForTest();
            AppLog.write("adb", "over ADB (tests only): the \"adb\" prefs as a fresh install has them");
        }
        if (intent.getBooleanExtra("adbTestPretend040", false)) {
            new AdbSettings(context).pretendUpgradeForTest();
            AppLog.write("adb", "over ADB (tests only): the prefs set as an upgrade from 0.4.0 with mode \"home\" would leave them");
        }
        boolean adbMore = intent.hasExtra("adbRequestAnyWifi") || intent.hasExtra("adbWindowMin") || intent.hasExtra("adbTestLoopback") || intent.getBooleanExtra("adbTestPretend040", false)
                || intent.getBooleanExtra("adbTestFresh", false);
        if (intent.hasExtra("adbMode") || intent.hasExtra("adbMaxForTest") || intent.hasExtra("adbTestRescueSec") || homeChange || adbMore) {
            AdbSettings adb = new AdbSettings(context);
            if (intent.hasExtra("adbRequestAnyWifi")) adb.setRequestAnyWifi(intent.getBooleanExtra("adbRequestAnyWifi", false));
            if (intent.hasExtra("adbWindowMin")) adb.setWindowMin(intent.getIntExtra("adbWindowMin", AdbSettings.WINDOW_DEFAULT));
            if (intent.hasExtra("adbTestLoopback")) adb.setTestLoopback(intent.getBooleanExtra("adbTestLoopback", false));
            if (intent.hasExtra("adbMaxForTest")) adb.setMaxForTest(intent.getIntExtra("adbMaxForTest", 0));
            if (intent.hasExtra("adbMode")) adb.setMode(intent.getStringExtra("adbMode"));
            Intent i = new Intent(AdbKeepModule.ACTION_SETTINGS);
            int rescue = intent.getIntExtra("adbTestRescueSec", 0);
            if (rescue > 0) i.putExtra(AdbKeepModule.EXTRA_RESCUE_SEC, rescue);
            int back = intent.getIntExtra("adbTestHomeBackSec", 0);
            if (back > 0) {
                i.putExtra(AdbKeepModule.EXTRA_HOME_BACK_SEC, back).putExtra(AdbKeepModule.EXTRA_HOME_BACK, homeBefore.home)
                        .putExtra(AdbKeepModule.EXTRA_OPEN_BACK, homeBefore.allowOpenForTest);
            }
            CoreService.start(context, i);
        }
        if (homeChange) CoreService.start(context, new Intent(WifiModule.ACTION_SETTINGS));
        if (intent.hasExtra("ambientWindow") || intent.hasExtra("ambientBeforeMin") || intent.hasExtra("ambientAfterMin") || intent.hasExtra("ambientHeadlamps")
                || intent.hasExtra("ambientPlace") || intent.hasExtra("ambientTestIn") || intent.hasExtra("ambientTestAdd") || intent.hasExtra("ambientTestClear")) {
            AmbientSettings a = new AmbientSettings(context);
            if (intent.hasExtra("ambientWindow")) a.setWindow(intent.getBooleanExtra("ambientWindow", false));
            if (intent.hasExtra("ambientBeforeMin")) a.setBeforeMin(intent.getIntExtra("ambientBeforeMin", 0));
            if (intent.hasExtra("ambientAfterMin")) a.setAfterMin(intent.getIntExtra("ambientAfterMin", 0));
            if (intent.hasExtra("ambientHeadlamps")) a.setHeadlamps(intent.getBooleanExtra("ambientHeadlamps", false));
            if (intent.hasExtra("ambientPlace")) a.setManualPlace(intent.getStringExtra("ambientPlace"));
            long now = System.currentTimeMillis();
            if (intent.getBooleanExtra("ambientTestClear", false)) a.setTestEvents("");
            if (intent.hasExtra("ambientTestIn")) a.setTestEvents(relative(intent.getStringExtra("ambientTestIn"), now));
            if (intent.hasExtra("ambientTestAdd")) {
                String more = relative(intent.getStringExtra("ambientTestAdd"), now);
                String had = a.testEvents();
                a.setTestEvents(had.isEmpty() ? more : had + "," + more);
            }
            CoreService.start(context, new Intent(AmbientModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("nightOn") || intent.hasExtra("nightDayOffsetMin") || intent.hasExtra("nightNightOffsetMin")) {
            NightSettings n = new NightSettings(context);
            if (intent.hasExtra("nightDayOffsetMin")) n.setDayOffsetMin(intent.getIntExtra("nightDayOffsetMin", 0));
            if (intent.hasExtra("nightNightOffsetMin")) n.setNightOffsetMin(intent.getIntExtra("nightNightOffsetMin", 0));
            if (intent.hasExtra("nightOn")) n.setOn(intent.getBooleanExtra("nightOn", false));
            CoreService.start(context, new Intent(NightModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("wifiOn") || intent.hasExtra("wifiAlways") || intent.hasExtra("wifiHome") || intent.hasExtra("wifiRepairStuck")) {
            WifiSettings w = new WifiSettings(context);
            if (intent.hasExtra("wifiOn")) w.setOn(intent.getBooleanExtra("wifiOn", false));
            if (intent.hasExtra("wifiAlways")) w.setAlways(intent.getBooleanExtra("wifiAlways", false));
            if (intent.hasExtra("wifiRepairStuck")) w.setRepairStuck(intent.getBooleanExtra("wifiRepairStuck", true));
            CoreService.start(context, new Intent(WifiModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("dealerVisit")) {
            new DealerSettings(context).setDealerVisit(intent.getBooleanExtra("dealerVisit", false));
            CoreService.start(context, new Intent(DealerModule.ACTION_SETTINGS));
        }
        if (intent.getBooleanExtra("dealerBack", false)) {
            new DealerSettings(context).setDealerVisit(false);
            CoreService.start(context, new Intent(DealerModule.ACTION_BACK));
        }
        String[] ha = { "haOn", "haHost", "haPort", "haTls", "haUser", "haPass", "haPrefix", "haDiscovery", "haName", "haCaB64", "haSensorOff", "haSensorOn", "haAway", "haAwayUrl" };
        boolean haChange = false;
        for (String k : ha) haChange |= intent.hasExtra(k);
        if (haChange) {
            dev.ex5.carkit.ha.HaSettings h = new dev.ex5.carkit.ha.HaSettings(context);
            StringBuilder refused = new StringBuilder();
            if (intent.hasExtra("haHost")) h.setHost(intent.getStringExtra("haHost"));
            if (intent.hasExtra("haTls")) h.setTls(intent.getBooleanExtra("haTls", false));
            if (intent.hasExtra("haPort") && !h.setPort(intent.getIntExtra("haPort", 0))) refused.append(" haPort");
            if (intent.hasExtra("haUser")) h.setUser(intent.getStringExtra("haUser"));
            if (intent.hasExtra("haPass")) h.setPassword(intent.getStringExtra("haPass"));
            if (intent.hasExtra("haAwayUrl") && h.setAwayUrl(intent.getStringExtra("haAwayUrl")) != null) refused.append(" haAwayUrl");
            if (intent.hasExtra("haAway")) h.setAway(intent.getBooleanExtra("haAway", false));
            if (intent.hasExtra("haPrefix") && !h.setPrefix(intent.getStringExtra("haPrefix"))) refused.append(" haPrefix");
            if (intent.hasExtra("haDiscovery") && !h.setDiscovery(intent.getStringExtra("haDiscovery"))) refused.append(" haDiscovery");
            if (intent.hasExtra("haName") && !h.setDeviceName(intent.getStringExtra("haName"))) refused.append(" haName");
            if (intent.hasExtra("haCaB64")) {
                String pem;
                try {
                    String b = intent.getStringExtra("haCaB64");
                    pem = b == null || b.isEmpty() ? "" : new String(android.util.Base64.decode(b, android.util.Base64.DEFAULT), java.nio.charset.StandardCharsets.US_ASCII);
                } catch (IllegalArgumentException e) {
                    pem = null;
                }
                if (pem == null || !h.setCa(pem)) refused.append(" haCaB64");
            }
            for (String[] kv : new String[][] { { "haSensorOff", "0" }, { "haSensorOn", "1" } }) {
                if (!intent.hasExtra(kv[0])) continue;
                String list = intent.getStringExtra(kv[0]);
                for (String k : list == null ? new String[0] : list.split(",")) {
                    if (!k.trim().isEmpty() && !h.setSensorOn(k.trim(), "1".equals(kv[1]))) refused.append(" ").append(kv[0]).append(":").append(k.trim());
                }
            }
            if (intent.hasExtra("haOn")) h.setEnabled(intent.getBooleanExtra("haOn", false));
            if (refused.length() > 0) AppLog.write("ha", "over ADB: not taken (not valid):" + refused);
            // 0.8.7: haTls given = as switched by hand (no test); else a new server or port is tested for TLS, as on the page
            boolean server = intent.hasExtra("haHost") || intent.hasExtra("haPort");
            if ("none".equals(intent.getStringExtra("haPin"))) h.setPin("");
            if (intent.hasExtra("haTls")) { h.setTlsOffByHand(!h.tls()); h.setTlsTested(true); }
            CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_SETTINGS));
            if (server && !intent.hasExtra("haTls")) CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_TLS_SAVED));
        }
        if (intent.getBooleanExtra("haTlsTest", false)) CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_TLS_TEST));
        if (intent.getBooleanExtra("haTlsUseName", false)) CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_TLS_NAME));
        if (intent.getBooleanExtra("haTlsTrust", false)) CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_TLS_TRUST));
        if (intent.hasExtra("adbWindow")) CoreService.start(context, new Intent(AdbKeepModule.ACTION_WINDOW).putExtra(AdbKeepModule.EXTRA_MINUTES, intent.getIntExtra("adbWindow", 0)));
        if (intent.hasExtra("useAa")) {
            new dev.ex5.carkit.wifi.WifiSettings(context).setUseAa(intent.getBooleanExtra("useAa", true));
            CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("aaCallPhone")) {
            new dev.ex5.carkit.wifi.WifiSettings(context).setCallPhone(intent.getBooleanExtra("aaCallPhone", true));
            CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_SETTINGS));
        }
        if (intent.getBooleanExtra("stopAa", false)) CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_STOP_AA));
        if (intent.getBooleanExtra("dialPhone", false)) CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_DIAL).putExtra(dev.ex5.carkit.aa.AaModule.EXTRA_SWAP, intent.getBooleanExtra("swap", false)));
        if (intent.getBooleanExtra("adbNewSecret", false)) CoreService.start(context, new Intent(AdbKeepModule.ACTION_NEW_SECRET));
        String[] aaKeys = { "aaRule", "aaParkDelaySec", "aaRadiusM", "aaJoinTimeoutSec", "aaHome" };
        boolean aaChange = false;
        for (String k : aaKeys) aaChange |= intent.hasExtra(k);
        if (aaChange) {
            WifiSettings w = new WifiSettings(context);
            if (intent.hasExtra("aaRule")) w.setAaRule(intent.getBooleanExtra("aaRule", true));
            if (intent.hasExtra("aaParkDelaySec")) w.setParkDelaySec(intent.getIntExtra("aaParkDelaySec", WifiSettings.PARK_DEFAULT));
            if (intent.hasExtra("aaRadiusM")) w.setHomeRadiusM(intent.getIntExtra("aaRadiusM", WifiSettings.RADIUS_DEFAULT));
            if (intent.hasExtra("aaJoinTimeoutSec")) w.setJoinTimeoutSec(intent.getIntExtra("aaJoinTimeoutSec", WifiSettings.JOIN_DEFAULT));
            if (intent.hasExtra("aaHome")) {
                String t = intent.getStringExtra("aaHome");
                String[] ll = t == null ? new String[0] : t.split(",");
                if (ll.length == 2) {
                    try { w.setHomePosition(Double.parseDouble(ll[0].trim()), Double.parseDouble(ll[1].trim()), "card", Float.NaN); }
                    catch (NumberFormatException e) { AppLog.write("aa", "over ADB: aaHome not taken (not \"lat,lon\")"); }
                } else w.clearHomePosition();
            }
            CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_SETTINGS));
        }
        if (intent.getBooleanExtra("aaHomeHere", false)) CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_HOME_HERE));
        if (intent.getBooleanExtra("aaToWifi", false)) CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_TO_WIFI));
        if (intent.getBooleanExtra("aaToAa", false)) CoreService.start(context, new Intent(dev.ex5.carkit.aa.AaModule.ACTION_TO_AA));
        String[] lsKeys = { "speakerVolume", "speakerMaxSec", "speakerBoostDb", "speakerBufferMs", "speakerSource", "speakerInput", "speakerStopAvas", "speakerTestHost", "speakerEcho",
                "speakerWhat", "speakerStopKmh", "speakerMusicVolume", "speakerInsideVolume", "speakerInStep", "speakerTrimMs", "speakerTestSound" };
        boolean lsChange = false;
        for (String k : lsKeys) lsChange |= intent.hasExtra(k);
        if (lsChange) {
            dev.ex5.carkit.speaker.SpeakerSettings ls = new dev.ex5.carkit.speaker.SpeakerSettings(context);
            if (intent.hasExtra("speakerVolume")) ls.setVolume(intent.getIntExtra("speakerVolume", 100));
            if (intent.hasExtra("speakerMaxSec")) ls.setMaxSec(intent.getIntExtra("speakerMaxSec", 120));
            if (intent.hasExtra("speakerBoostDb")) ls.setBoostDb(intent.getIntExtra("speakerBoostDb", 12));
            if (intent.hasExtra("speakerBufferMs")) ls.setBufferMs(intent.getIntExtra("speakerBufferMs", 100));
            if (intent.hasExtra("speakerSource")) ls.setSource(intent.getStringExtra("speakerSource"));
            if (intent.hasExtra("speakerInput")) ls.setInput(intent.getStringExtra("speakerInput"));
            if (intent.hasExtra("speakerStopAvas")) ls.setStopAvas(intent.getBooleanExtra("speakerStopAvas", true));
            if (intent.hasExtra("speakerTestHost")) ls.setTestHost(intent.getStringExtra("speakerTestHost"));
            if (intent.hasExtra("speakerTestSound")) ls.setTestSound(intent.getStringExtra("speakerTestSound"));
            if (intent.hasExtra("speakerWhat")) ls.setWhat(intent.getStringExtra("speakerWhat"));
            if (intent.hasExtra("speakerStopKmh")) ls.setStopKmh(intent.getIntExtra("speakerStopKmh", 0));
            if (intent.hasExtra("speakerMusicVolume")) ls.setMusicVolume(intent.getIntExtra("speakerMusicVolume", 60));
            if (intent.hasExtra("speakerInsideVolume")) ls.setInsideVolume(intent.getIntExtra("speakerInsideVolume", 100));
            if (intent.hasExtra("speakerInStep")) ls.setInStep(intent.getBooleanExtra("speakerInStep", true));
            if (intent.hasExtra("speakerTrimMs")) ls.setTrimMs(intent.getIntExtra("speakerTrimMs", 0));
            if (intent.hasExtra("speakerEcho")) ls.setEcho(intent.getBooleanExtra("speakerEcho", true));
            CoreService.start(context, new Intent(dev.ex5.carkit.speaker.SpeakerModule.ACTION_SETTINGS));
        }
        if (intent.hasExtra("speakerTalk")) CoreService.start(context, new Intent(dev.ex5.carkit.speaker.SpeakerModule.ACTION_TALK)
                .putExtra(dev.ex5.carkit.speaker.SpeakerModule.EXTRA_ON, intent.getBooleanExtra("speakerTalk", false)).putExtra(dev.ex5.carkit.speaker.SpeakerModule.EXTRA_WHO, "ADB"));
        if (intent.getBooleanExtra("speakerCheck", false)) CoreService.start(context, new Intent(dev.ex5.carkit.speaker.SpeakerModule.ACTION_CHECK));
        if (intent.getBooleanExtra("speakerRestore", false)) CoreService.start(context, new Intent(dev.ex5.carkit.speaker.SpeakerModule.ACTION_RESTORE));
        // 0.8.x: measure the way back from the outside speaker (a quiet 3 s sweep, about 5 s in all; only while the car stands still)
        if (intent.getBooleanExtra("speakerMeasure", false)) CoreService.start(context, new Intent(dev.ex5.carkit.speaker.SpeakerModule.ACTION_MEASURE)
                .putExtra(dev.ex5.carkit.speaker.SpeakerModule.EXTRA_LEVEL, intent.getIntExtra("speakerMeasureLevel", dev.ex5.carkit.speaker.EchoPath.LEVEL_DEFAULT)));
        if (intent.getBooleanExtra("haTestCrash", false)) CoreService.start(context, new Intent(dev.ex5.carkit.ha.HaLink.ACTION_TEST_CRASH));
        if (intent.getBooleanExtra("adbCheck", false)) {
            CoreService.start(context, new Intent(AdbKeepModule.ACTION_CHECK).putExtra(AdbKeepModule.EXTRA_LOG, true));
        }
        setResultCode(1);
        setResultData("ok");
    }

    /** "set:-60,rise:25" (seconds from now) as "set:<ms>,rise:<ms>". */
    private static String relative(String text, long now) {
        StringBuilder out = new StringBuilder();
        if (text == null) return "";
        for (String part : text.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2) continue;
            try {
                long at = now + Long.parseLong(kv[1].trim().replace("+", "")) * 1000L;
                out.append(out.length() == 0 ? "" : ",").append(kv[0].trim()).append(':').append(at);
            } catch (NumberFormatException ignored) { }
        }
        return out.toString();
    }
}

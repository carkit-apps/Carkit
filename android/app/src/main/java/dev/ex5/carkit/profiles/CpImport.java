package dev.ex5.carkit.profiles;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.ambient.AmbientSettings;
import dev.ex5.carkit.comfort.ComfortSettings;
import dev.ex5.carkit.comfort.Ids;
import dev.ex5.carkit.comfort.MassageRules;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.night.NightSettings;

/**
 * 0.10.0: "Import from Custom Profiles", once, by hand: what it does for each driver, set up the same in Carkit. Only what is
 * switched on there is taken (a function that is off there leaves Carkit's own settings as they are). Carkit then waits until
 * the switch there is off (Profiles.blocked), so nothing is done twice and nothing is missed in between.
 */
public final class CpImport {
    private CpImport() {}

    /** One driver's part, as lines to read; empty = nothing to take. */
    public static List<String> lines(CpState s, int p) {
        List<String> l = new ArrayList<>();
        massage(l, "Driver\u2019s seat massage", s.on(p, CpState.BELT_DRIVER), s.on(p, CpState.WAKE_DRIVER), s.value(p, CpState.STRENGTH_DRIVER, 1));
        massage(l, "Passenger\u2019s seat massage", s.on(p, CpState.BELT_PASSENGER), s.on(p, CpState.WAKE_PASSENGER), s.value(p, CpState.STRENGTH_PASSENGER, 1));
        if (!l.isEmpty()) l.add("Massage length: " + (s.keepOnMin(p) == 0 ? "the car decides" : s.keepOnMin(p) + " min") + (s.on(p, CpState.STOP_PARK) ? ", stops in P" : ", goes on in P"));
        boolean n = s.on(p, CpState.AMBIENT_NIGHT), h = s.on(p, CpState.AMBIENT_HEADLAMPS);
        if (n || h) l.add("Ambient lights: " + (n && h ? "from sunset to sunrise, and with the headlights" : n ? "from sunset to sunrise" : "with the headlights"));
        if (s.on(p, CpState.NIGHT_AUTO)) l.add("Night mode by sunrise and sunset");
        return l;
    }

    private static void massage(List<String> l, String seat, boolean belt, boolean wake, int strength) {
        if (!belt && !wake) return;
        l.add(seat + ": " + (belt && wake ? "when the car wakes up or you drive off with the belt on" : belt ? "when you drive off with the belt on" : "when the car wakes up")
                + ", " + MassageRules.STRENGTHS[strength(strength)].toLowerCase(java.util.Locale.US));
    }

    private static int strength(int v) { return MassageRules.clamp(v, 1, 3); }

    /** Every driver in use. */
    public static void run(Context c, CpState s) {
        for (int p : s.inUse()) {
            Profiles.seed(c, Profiles.active(), p);
            ComfortSettings m = new ComfortSettings(c, p);
            boolean any = false;
            for (int area : new int[] { Ids.DRIVER, Ids.PASSENGER }) {
                boolean d = area == Ids.DRIVER;
                boolean belt = s.on(p, d ? CpState.BELT_DRIVER : CpState.BELT_PASSENGER), wake = s.on(p, d ? CpState.WAKE_DRIVER : CpState.WAKE_PASSENGER);
                if (!belt && !wake) continue;
                any = true;
                m.setMassageBelt(area, belt);
                m.setMassageWake(area, wake);
                m.setMassageStrength(area, strength(s.value(p, d ? CpState.STRENGTH_DRIVER : CpState.STRENGTH_PASSENGER, 1)));
                m.setMassageOn(area, true);
            }
            if (any) {
                m.setMassageStopAfter(s.keepOnMin(p));
                m.setMassageStopInP(s.on(p, CpState.STOP_PARK));
                // the same as there: every trip, any number a day
                m.setMassageEvery(1);
                m.setMassagePerDay(MassageRules.NO_DAY_LIMIT);
            }
            if (!s.doing(CpState.AMBIENT, p).isEmpty()) {
                AmbientSettings a = new AmbientSettings(c, p);
                a.setWindow(s.on(p, CpState.AMBIENT_NIGHT));
                a.setHeadlamps(s.on(p, CpState.AMBIENT_HEADLAMPS));
            }
            if (s.on(p, CpState.NIGHT_AUTO)) new NightSettings(c, p).setOn(true);
            AppLog.write("profiles", "imported for driver profile number " + (p + 1) + ": " + lines(s, p).size() + " settings");
        }
    }
}

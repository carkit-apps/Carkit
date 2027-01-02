package dev.ex5.carkit.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.IOException;

import dev.ex5.carkit.BuildConfig;
import dev.ex5.carkit.aaunlock.AdbLocal;
import dev.ex5.carkit.look.LookSettings;

/**
 * 0.11.6: root on the head unit. Some functions run a command as another Android user (root, or the car's system user)
 * through the head unit's own ADB and its "su". Development builds of the car's software have a su that allows it; others
 * refuse ("su: cannot run as root in production builds"). It is asked once ("su 0 id -u"), the answer is kept for this
 * software version of the car and this version of Carkit (a no is asked again when Carkit is opened, once per start);
 * when it is no, these functions do nothing and their pages say why.
 *
 * Every root command goes through as() and need(), so another way to root would be added here only.
 */
public final class Root {
    public static final int UNKNOWN = 0, YES = 1, NO = 2;
    private static final String SU = "/system/xbin/su", LOG = "root";
    private static final long ASK_MS = 10_000;

    /** The head unit does not give root: nothing was done. */
    public static final class Refused extends IOException {
        public Refused(String said) { super("your car's software doesn't give Carkit root access (" + said + ")"); }
    }

    private static volatile int state = UNKNOWN;
    private static volatile String said = "";
    private static volatile String su = SU;
    private static volatile Runnable listener;
    private static volatile boolean again;
    private static SharedPreferences prefs;

    private Root() { }

    /** What the answer was for: another software version, or another Carkit, asks again. */
    private static String version() { return Build.FINGERPRINT + "|" + BuildConfig.VERSION_CODE; }

    public static synchronized void init(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences("root", Context.MODE_PRIVATE);
        String test = new LookSettings(c).testSu();
        su = test.isEmpty() ? SU : test;
        boolean same = version().equals(prefs.getString("version", ""));
        state = same ? prefs.getInt("state", UNKNOWN) : UNKNOWN;
        said = same ? prefs.getString("said", "") : "";
    }

    public static boolean known() { return state != UNKNOWN; }
    /** The car said no. Not known counts as "try". */
    public static boolean refused() { return state == NO; }
    public static int state() { return state; }
    /** What the car answered, when it said no. */
    public static String said() { return said; }

    /** Told when the answer changes; on any thread. */
    static void listen(Runnable r) { listener = r; }

    /** The next need() asks the car again; until it answers, what was known stays. */
    static void askAgain() { again = true; }

    /** The command line that runs the rest as this Android user (0 = root). */
    public static String as(int uid, String rest) { return su + " " + uid + " " + rest; }

    /** Before the first root command of a connection: asks the car if that is not known yet. Refused when it says no. */
    public static void need(AdbLocal a) throws IOException {
        if (state == UNKNOWN || again) {
            again = false;
            String out = a.shell(as(0, "id -u") + " 2>&1", ASK_MS);
            if (judge(out) == NO) out = a.shell(as(0, "id -u") + " 2>&1", ASK_MS);     // (a no is kept: not on one answer)
            int j = judge(out);
            if (j != UNKNOWN) {
                AppLog.write(LOG, j == YES ? "the head unit gives root" : "the head unit does NOT give root: " + last(out));
                set(j, j == NO ? last(out) : "");
            }
        }
        if (state == NO) throw new Refused(said);
    }

    /** What "id -u" as root answered: "0" = yes, nothing = not known, anything else = no. */
    static int judge(String out) {
        String l = last(out);
        return l.isEmpty() ? UNKNOWN : l.equals("0") ? YES : NO;
    }

    static String last(String out) {
        String[] lines = (out == null ? "" : out).trim().split("\n");
        String l = lines[lines.length - 1].trim();
        return l.length() > 160 ? l.substring(0, 160) : l;
    }

    private static synchronized void set(int s, String why) {
        boolean other = s != state;
        state = s;
        said = why;
        if (prefs != null) prefs.edit().putString("version", version()).putInt("state", s).putString("said", why).apply();
        Runnable r = listener;
        if (other && r != null) r.run();
    }
}

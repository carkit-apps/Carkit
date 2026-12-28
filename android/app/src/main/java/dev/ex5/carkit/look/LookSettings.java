package dev.ex5.carkit.look;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Car appearance's settings ("look" preferences): the look chosen on the screen, the look last put on the car and in
 * which start of the head unit (its mounts end with that start), "put it back after every restart" (off by default)
 * and the start it was last put back in. The test settings work on the emulator only.
 */
public final class LookSettings {
    private final SharedPreferences prefs;

    public LookSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("look", Context.MODE_PRIVATE);
    }

    /** The look chosen on the screen (not yet on the car, perhaps). */
    public Look chosen() { return Look.parse(prefs.getString("chosen", applied().key())); }
    public void setChosen(Look l) { prefs.edit().putString("chosen", l.key()).apply(); }

    /** The look last put on the car ("Back to original" makes it the original). */
    public Look applied() { return Look.parse(prefs.getString("applied", Look.ORIGINAL.key())); }
    /** The head unit's boot_id when it was put on ("" for none). */
    public String appliedBoot() { return prefs.getString("appliedBoot", ""); }
    public void setApplied(Look l, String bootId) { prefs.edit().putString("applied", l.key()).putString("appliedBoot", bootId).commit(); }

    public boolean auto() { return prefs.getBoolean("auto", false); }
    public void setAuto(boolean on) { prefs.edit().putBoolean("auto", on).commit(); }

    /** The boot_id in which the look was last put back by itself (once per start of the head unit). */
    public String autoBoot() { return prefs.getString("autoBoot", ""); }
    public void setAutoBoot(String bootId) { prefs.edit().putString("autoBoot", bootId).commit(); }

    // ------------------------------------------------------------------ 0.8.4: the fast put-back, the tries, the owed restart

    /** The look whose files were last copied to the head unit's /data/local/tmp/avmlook by a full apply ("" = none). */
    public String carFilesLook() { return prefs.getString("carFilesLook", ""); }

    /** Their MD5s, by name, as the copy reported them (empty = none known). */
    public java.util.Map<String, String> carFilesMd5() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        for (String p : prefs.getString("carFilesMd5", "").split(";")) {
            int i = p.indexOf('=');
            if (i > 0 && i < p.length() - 1) m.put(p.substring(0, i), p.substring(i + 1));
        }
        return m;
    }

    /** After a full apply (null or empty: the files are gone or unknown). */
    public void setCarFiles(Look look, java.util.Map<String, String> md5) {
        StringBuilder sb = new StringBuilder();
        if (md5 != null) for (java.util.Map.Entry<String, String> e : md5.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        boolean none = look == null || sb.length() == 0;
        prefs.edit().putString("carFilesLook", none ? "" : look.key()).putString("carFilesMd5", none ? "" : sb.toString()).commit();
    }

    /** The put-back's failed tries in the start of the head unit named by triesBoot. */
    public int tries() { return prefs.getInt("tries", 0); }
    public String triesBoot() { return prefs.getString("triesBoot", ""); }
    public void setTries(String bootId, int n) { prefs.edit().putString("triesBoot", bootId).putInt("tries", n).commit(); }

    /** The start of the head unit in which a restart of the 360 view is owed ("" = none). */
    public String owedBoot() { return prefs.getString("owedBoot", ""); }
    public void setOwedBoot(String bootId) { prefs.edit().putString("owedBoot", bootId == null ? "" : bootId).commit(); }

    // ------------------------------------------------------------------ tests (emulator only)

    /** Whether this runs on Android's emulator (the test settings count only there). */
    public static boolean emulator() {
        String hw = Build.HARDWARE == null ? "" : Build.HARDWARE;
        return hw.equals("ranchu") || hw.equals("goldfish");
    }

    private String test(String key) { return emulator() ? prefs.getString("test." + key, "") : ""; }

    /** The parking view's image folder ("" = the car's). */
    public String testImageDir() { return test("imageDir"); }
    /** The gear to assume ("" = the car's). */
    public String testGear() { return test("gear"); }
    /** The adbd to use, host:port ("" = 127.0.0.1 and adbd's port). */
    public String testAdb() { return test("adb"); }
    /** 0.11.6: the su to use ("" = the head unit's), core.Root. */
    public String testSu() { return test("su"); }
    /** The service to restart ("" = geely_aps). */
    public String testService() { return test("service"); }
    /** 0.8.4: the binder service waited for after the restart ("" = AVMBinderService; "-" = none). */
    public String testBinder() { return test("binder"); }

    public void setTest(String key, String value) { prefs.edit().putString("test." + key, value == null ? "" : value).commit(); }
}

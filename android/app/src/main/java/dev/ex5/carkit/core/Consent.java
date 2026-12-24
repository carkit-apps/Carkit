package dev.ex5.carkit.core;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * 0.10.1: "Experimental software: read this before you use it" (ConsentActivity). Until a person has ticked and accepted
 * it, nothing of a new install runs: CoreService.start, the one way in, asks mayRun first. An install that was already in
 * use before 0.10.1 keeps working after the update, and is asked at the next opening of the screen. Asked once, and again
 * only when the terms change in substance (TERMS).
 */
public final class Consent {
    /** The version of the text in strings_consent.xml. */
    public static final int TERMS = 1;
    private static final String FILE = "consent", ACCEPTED = "accepted", AT = "acceptedAt", IN_USE = "inUseBefore";

    private Consent() {}

    /** Settles, once, whether this install was in use before there was a question. Called first thing in the process. */
    public static synchronized void look(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains(IN_USE)) return;
        String[] files = new File(c.getApplicationInfo().dataDir, "shared_prefs").list();
        p.edit().putBoolean(IN_USE, usedBefore(files)).commit();
    }

    /** Settings of any kind were there already. */
    static boolean usedBefore(String[] files) {
        if (files != null) for (String f : files) if (f.endsWith(".xml") && !f.equals(FILE + ".xml")) return true;
        return false;
    }

    public static boolean accepted(Context c) { return prefs(c).getInt(ACCEPTED, 0) >= TERMS; }

    /** Whether anything may run at all. */
    public static boolean mayRun(Context c) {
        look(c);
        return accepted(c) || prefs(c).getBoolean(IN_USE, false);
    }

    public static void accept(Context c, String how) {
        look(c);
        prefs(c).edit().putInt(ACCEPTED, TERMS).putLong(AT, System.currentTimeMillis()).commit();
        AppLog.write("app", "the terms (version " + TERMS + ") were accepted " + how);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }
}

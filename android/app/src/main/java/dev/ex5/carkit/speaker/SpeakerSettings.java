package dev.ex5.carkit.speaker;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The Loudspeaker, in the preferences ("speaker"): volume (0..300 %, default 200 in 0.6.1, 300 since 0.6.8; 100 % = 0.6.0's loudest), maxSec (most seconds of one talk,
 * 30..300, default 120), source (the microphone's Android source: mic, voice_communication, voice_recognition,
 * camcorder, unprocessed; default mic), input (the chosen input device as "type:name", "" = Android's choice),
 * boostDb (0..30, default 12), bufferMs (the cluster's play buffer, 40..500, default 100), stopAvas (pause AVAS
 * while talking, default true; false = leave it running, for a test on the car whether both can play).
 *
 * 0.6.8: volume 300 by default (the most),
 * and once for an existing install too (volumeMax068); echo (cancel the outside speaker's echo in the microphone,
 * default true); echoDelayMs (the echo's delay last found, kept for the next talk; -1 = not found yet).
 *
 * Tests only: testHost ("host:port" instead of 198.18.44.2:22). The cluster's login (root, the empty password) is no secret and is not stored here. Written by Carkit itself: hostKey (the cluster's SSH
 * host key fingerprint first seen, to note a change in the log).
 */
public final class SpeakerSettings {
    public static final int VOLUME_DEFAULT = 300, MAX_DEFAULT = 120, MAX_MIN = 30, MAX_MAX = 300, BOOST_DEFAULT = 12, BUFFER_DEFAULT = 100;
    public static final String[] SOURCES = { "mic", "voice_communication", "voice_recognition", "camcorder", "unprocessed" };

    private final SharedPreferences prefs;

    public SpeakerSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("speaker", Context.MODE_PRIVATE);
    }

    /** 0.6.8, once: the volume to the most also where it was set before. True when it was changed. */
    public boolean volumeToMaxOnce() {
        if (prefs.getBoolean("volumeMax068", false)) return false;
        boolean had = prefs.contains("volume") && prefs.getInt("volume", VOLUME_DEFAULT) != VOLUME_DEFAULT;
        prefs.edit().putBoolean("volumeMax068", true).remove("volume").apply();
        return had;
    }

    public int volume() { return clamp(prefs.getInt("volume", VOLUME_DEFAULT), 0, Gain.VOLUME_MAX); }
    public int maxSec() { return clamp(prefs.getInt("maxSec", MAX_DEFAULT), MAX_MIN, MAX_MAX); }
    public String source() { String s = prefs.getString("source", "mic"); for (String k : SOURCES) if (k.equals(s)) return s; return "mic"; }
    public String input() { return prefs.getString("input", ""); }
    public int boostDb() { return clamp(prefs.getInt("boostDb", BOOST_DEFAULT), 0, 30); }
    public int bufferMs() { return clamp(prefs.getInt("bufferMs", BUFFER_DEFAULT), 40, 500); }
    public boolean stopAvas() { return prefs.getBoolean("stopAvas", true); }
    public String testHost() { return prefs.getString("testHost", ""); }
    public String hostKey() { return prefs.getString("hostKey", ""); }
    public boolean echo() { return prefs.getBoolean("echo", true); }
    public int echoDelayMs() { return prefs.getInt("echoDelayMs", -1); }

    public void setVolume(int v) { prefs.edit().putInt("volume", clamp(v, 0, Gain.VOLUME_MAX)).apply(); }
    public void setMaxSec(int v) { prefs.edit().putInt("maxSec", clamp(v, MAX_MIN, MAX_MAX)).apply(); }
    public void setSource(String s) { for (String k : SOURCES) if (k.equals(s)) { prefs.edit().putString("source", s).apply(); return; } }
    public void setInput(String s) { prefs.edit().putString("input", s == null ? "" : s).apply(); }
    public void setBoostDb(int v) { prefs.edit().putInt("boostDb", clamp(v, 0, 30)).apply(); }
    public void setBufferMs(int v) { prefs.edit().putInt("bufferMs", clamp(v, 40, 500)).apply(); }
    public void setStopAvas(boolean on) { prefs.edit().putBoolean("stopAvas", on).apply(); }
    public void setTestHost(String s) { prefs.edit().putString("testHost", s == null ? "" : s.trim()).apply(); }
    public void setHostKey(String s) { prefs.edit().putString("hostKey", s == null ? "" : s).apply(); }
    public void setEcho(boolean on) { prefs.edit().putBoolean("echo", on).apply(); }
    public void setEchoDelayMs(int ms) { prefs.edit().putInt("echoDelayMs", ms < 0 ? -1 : Math.min(ms, 2000)).apply(); }

    /** Android's MediaRecorder.AudioSource number for a source name. */
    public static int sourceId(String name) {
        switch (name) {
            case "voice_communication": return 7;
            case "voice_recognition": return 6;
            case "camcorder": return 5;
            case "unprocessed": return 9;
            default: return 1;     // MIC
        }
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}

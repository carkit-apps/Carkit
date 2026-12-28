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
 * 0.11.0: what (what plays outside: "mic", "car" = the other apps' sound, "both"; default mic); stopKmh (0..130, the
 * speed above which it stops and AVAS plays again; default 0 = standing still); musicVolume (outside, 0..100 %) and
 * insideVolume (0..100 %, only while the car's sound plays outside); inStep (inside as late as outside, default true)
 * and trimMs (-200..200, the inside a little later or sooner): both unused since 0.11.1 (MusicStream).
 *
 * Tests only: testHost ("host:port" instead of 198.18.44.2:22). The cluster's login (root, the empty password) is no secret and is not stored here. Written by Carkit itself: hostKey (the cluster's SSH
 * host key fingerprint first seen, to note a change in the log).
 */
public final class SpeakerSettings {
    public static final int VOLUME_DEFAULT = 300, MAX_DEFAULT = 120, MAX_MIN = 30, MAX_MAX = 300, BOOST_DEFAULT = 12, BUFFER_DEFAULT = 100;
    public static final String[] SOURCES = { "mic", "voice_communication", "voice_recognition", "camcorder", "unprocessed" };

    public static final String MIC = "mic", CAR = "car", BOTH = "both";
    public static final int STOP_MAX = 130, TRIM_MAX = 200, MUSIC_DEFAULT = 60;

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
    /** Tests only: a script the helper runs instead of reading the car's sound (SoundTap). */
    public String testSound() { return prefs.getString("testSound", ""); }
    public void setTestSound(String s) { prefs.edit().putString("testSound", s == null ? "" : s.trim()).apply(); }
    public String hostKey() { return prefs.getString("hostKey", ""); }
    public boolean echo() { return prefs.getBoolean("echo", true); }
    public int echoDelayMs() { return prefs.getInt("echoDelayMs", -1); }

    /** 0.11.6: the car's sound is read as root; without it only the microphone (the choice is kept). */
    public String what() { if (dev.ex5.carkit.core.Root.refused()) return MIC; String w = prefs.getString("what", MIC); return CAR.equals(w) || BOTH.equals(w) ? w : MIC; }
    public int stopKmh() { return clamp(prefs.getInt("stopKmh", 0), 0, STOP_MAX); }
    public int musicVolume() { return clamp(prefs.getInt("musicVolume", MUSIC_DEFAULT), 0, 100); }
    public int insideVolume() { return clamp(prefs.getInt("insideVolume", 100), 0, 100); }
    public boolean inStep() { return prefs.getBoolean("inStep", true); }
    public int trimMs() { return clamp(prefs.getInt("trimMs", 0), -TRIM_MAX, TRIM_MAX); }

    public void setWhat(String w) { prefs.edit().putString("what", CAR.equals(w) || BOTH.equals(w) ? w : MIC).apply(); }
    public void setStopKmh(int v) { prefs.edit().putInt("stopKmh", clamp(v, 0, STOP_MAX)).apply(); }
    public void setMusicVolume(int v) { prefs.edit().putInt("musicVolume", clamp(v, 0, 100)).apply(); }
    public void setInsideVolume(int v) { prefs.edit().putInt("insideVolume", clamp(v, 0, 100)).apply(); }
    public void setInStep(boolean on) { prefs.edit().putBoolean("inStep", on).apply(); }
    public void setTrimMs(int v) { prefs.edit().putInt("trimMs", clamp(v, -TRIM_MAX, TRIM_MAX)).apply(); }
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

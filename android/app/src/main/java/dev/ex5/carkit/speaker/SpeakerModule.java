package dev.ex5.carkit.speaker;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import dev.ex5.carkit.BuildConfig;
import dev.ex5.carkit.aa.AaModule;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * "Loudspeaker" (0.6.0): the car's microphone, live, through the outside (AVAS) speaker. SpeakerRules has the rules;
 * ClusterScript the commands on the instrument cluster; Ssh the connection to it; Gain the volume and the limiter.
 *
 * A talk: connect to root@198.18.44.2:22 (as Custom Profiles does), look once per run of Carkit what the cluster has
 * (logged), open the microphone, start the guard unit on the cluster (it pauses AVAS and gives it back whatever
 * happens), start aplay on plughw:0,11 reading from the SSH channel, and send 10 ms blocks of 16-bit stereo PCM
 * while a heartbeat runs once a second. The end: microphone off, the stream's input closed, the guard stopped (AVAS
 * back), the connection closed. If Carkit or the head unit dies mid-talk, the guard ends 5 s after the last
 * heartbeat and gives AVAS back by itself.
 *
 * Threads: the rules run on the service's worker thread; each talk has a thread of its own for the cluster (connect,
 * start, heartbeat, stop), one for the microphone and one that sends. Works on the car.
 *
 * 0.6.8: the echo canceller (EchoCanceller) between the microphone and Gain. It is given every block exactly as sent
 * (the sending thread) and takes that sound's echo out of the microphone. It is kept from one talk to the next (what
 * it learnt: the echo's delay and path), and the delay is also kept in the settings for the next run of Carkit.
 *
 * 0.8.2: at 48 kHz (the EX5's microphone) the sound goes through SpeechChain instead: what a public-address system
 * that hears itself does (feedback canceller, noise suppression, feedback-safe cuts from the measured way back,
 * gate, level control, compressor, limiter, frequency shifter, howl notches). The microphone is read in 8 ms blocks;
 * each block sent is given back to it (with how far the microphone had got), and the heartbeat gives it the
 * cluster's latency. The way back is measured once ("Measure the echo": a quiet 3 s sweep outside) and kept in
 * files/speaker/echo-model.txt; until then the one measured on an EX5 (assets) is used. At another
 * rate the 0.6.8 path (EchoCanceller + Gain) is used.
 */
public final class SpeakerModule implements Module, SpeakerRules.Host {
    public static final String ACTION_TALK = "dev.ex5.carkit.speaker.TALK";
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.speaker.SETTINGS";
    public static final String ACTION_CHECK = "dev.ex5.carkit.speaker.CHECK";
    public static final String ACTION_RESTORE = "dev.ex5.carkit.speaker.RESTORE";
    public static final String ACTION_SCREEN_LEFT = "dev.ex5.carkit.speaker.SCREEN_LEFT";
    public static final String ACTION_MEASURE = "dev.ex5.carkit.speaker.MEASURE";
    // 0.11.0: the page is open again (the microphone of "Both" comes back); Android's "copy the sound?" question on or off
    public static final String ACTION_SCREEN_BACK = "dev.ex5.carkit.speaker.SCREEN_BACK";
    public static final String ACTION_ASK = "dev.ex5.carkit.speaker.ASK";
    /** The answer to Android's question (the Intent ProjectionActivity got). */
    public static final String EXTRA_PROJECTION = "projection";
    /** The cluster's buffer for the car's sound alone: nobody waits for it, so rather no gaps. */
    private static final int MUSIC_BUFFER_MS = 250;
    public static final String EXTRA_ON = "on", EXTRA_WHO = "who", EXTRA_LEVEL = "level";
    private static final String PART = "speaker";
    private static final int CONNECT_MS = 5000, QUEUE_BLOCKS = 12;

    private final Context context;
    private final Handler handler;
    private final SpeakerSettings settings;
    private final SpeakerRules rules;
    private final ClusterScript script = new ClusterScript();
    private volatile Session session;
    private int sessions;
    private boolean running;

    // the car
    private int gearCurrent = Integer.MIN_VALUE, gearSelected = Integer.MIN_VALUE;
    private float speedKmh = Float.NaN;
    private boolean vhalUp;

    // what the screen and the log show
    private volatile float factor = 1f;
    private volatile int volumePct = SpeakerSettings.VOLUME_DEFAULT;
    private volatile String check = "", checkText = "", checkKind = "", lastProbe = "", probeMissing = "";
    private volatile long checkAt, probeAt;
    private volatile boolean probedThisRun;
    private volatile String server = "", avasBefore = "", avasAfter = "", micText = "", lastNote = "";
    private volatile String clusterHost = ClusterScript.HOST + ":" + ClusterScript.PORT;
    private volatile Thread side;
    // 0.11.0: the car's sound: Android's permission for this time, and why the inside could not be reached
    private final dev.ex5.carkit.adb.AdbKeepModule adb;
    private Intent projectionAnswer;
    private volatile String insideWhy = "", askText = "";
    // 0.6.8: the echo canceller (kept between talks; made again only for another sample rate)
    private volatile EchoCanceller aec;
    // 0.8.2: the speech chain (kept between talks: what the canceller learnt, the delay), its last log line
    private volatile SpeechChain chain;
    private volatile String chainText = "";
    private volatile long talkEndAt;
    // 0.8.x: the echo measurement asked for (the sweep's amplitude; 0 = a normal talk), and the last result
    private volatile int measureAsked;
    private volatile String measureText = "";
    private volatile long measureAt;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            rules.tick(System.currentTimeMillis());
            if (rules.busy()) handler.postDelayed(this, 1000);
        }
    };

    public SpeakerModule(Context context, Handler handler, dev.ex5.carkit.adb.AdbKeepModule adb) {
        this.adb = adb;
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.settings = new SpeakerSettings(context);
        this.rules = new SpeakerRules(this);
    }

    @Override public void start() {
        running = true;
        if (settings.volumeToMaxOnce()) log("0.6.8: the volume is now 300 % (the most), as asked; the slider sets it lower");
        applySettings();
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(tick);
        if (rules.active()) rules.talk(false, System.currentTimeMillis(), "Carkit stopped");
    }

    @Override public void onVhalConnected() { vhalUp = true; drive(); }

    @Override public void onVhalDisconnected(String why) {
        vhalUp = false;
        gearCurrent = gearSelected = Integer.MIN_VALUE;
        speedKmh = Float.NaN;
        drive();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean changed = false;
        for (Proto.PropValue v : values) {
            if ((v.prop == Vhal.CURRENT_GEAR || v.prop == Vhal.GEAR_SELECTION) && v.hasInt() && v.status == 0) {
                int g = v.ints.get(0);
                if (v.prop == Vhal.CURRENT_GEAR) { changed |= g != gearCurrent; gearCurrent = g; }
                else { changed |= g != gearSelected; gearSelected = g; }
            } else if (v.prop == Vhal.SPEED && v.status == 0) {
                float f = v.asFloat();
                if (!Float.isNaN(f)) {
                    float kmh = Math.abs(f) * 3.6f;
                    changed |= Float.isNaN(speedKmh) || Math.abs(kmh - speedKmh) >= 0.1f;
                    speedKmh = kmh;
                }
            }
        }
        if (changed) drive();
    }

    private String gear() {
        int g = gearCurrent != Integer.MIN_VALUE ? gearCurrent : gearSelected;
        return g == Integer.MIN_VALUE ? "" : AaModule.gearText(g);
    }

    private void drive() {
        boolean known = vhalUp && (!gear().isEmpty() || !Float.isNaN(speedKmh));
        rules.drive(gear(), speedKmh, known, System.currentTimeMillis());
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        if (ACTION_TALK.equals(a)) {
            boolean on = intent.getBooleanExtra(EXTRA_ON, false);
            String who = intent.getStringExtra(EXTRA_WHO);
            applySettings();
            rules.setMicAllowed(micPermission());
            if (on && side != null) { AppLog.write(PART, "talk refused: a check of the cluster is running"); return true; }
            if (on && !rules.busy()) {
                projectionAnswer = intent.getParcelableExtra(EXTRA_PROJECTION);
                boolean music = !SpeakerSettings.MIC.equals(settings.what());
                // (without Android's answer only a refusal can come of it: the rules say why, or the start does)
                rules.setMusic(music);
            }
            rules.talk(on, System.currentTimeMillis(), who == null ? "the screen" : who);
            return true;
        }
        if (ACTION_SCREEN_LEFT.equals(a) || ACTION_SCREEN_BACK.equals(a)) {
            boolean back = ACTION_SCREEN_BACK.equals(a);
            if (!back) rules.screenLeft(System.currentTimeMillis());
            pageOpen = back;
            Session ss = session;
            MusicStream m = ss == null ? null : ss.music;
            if (m != null) m.microphone(back);
            return true;
        }
        if (ACTION_ASK.equals(a)) { askEachTime(intent.getBooleanExtra(EXTRA_ON, true)); return true; }
        if (ACTION_SETTINGS.equals(a)) { applySettings(); return true; }
        if (ACTION_CHECK.equals(a)) { sideJob(true); return true; }
        if (ACTION_MEASURE.equals(a)) {
            applySettings();
            rules.setMicAllowed(micPermission());
            if (rules.busy() || side != null) { log("measurement refused: a talk or a check is running"); return true; }
            rules.setMusic(false);
            measureAsked = Math.max(100, Math.min(6000, intent.getIntExtra(EXTRA_LEVEL, EchoPath.LEVEL_DEFAULT)));
            if (!rules.talk(true, System.currentTimeMillis(), "the echo measurement")) measureAsked = 0;
            return true;
        }
        if (ACTION_RESTORE.equals(a)) { sideJob(false); return true; }
        return false;
    }

    private void applySettings() {
        factor = Gain.factor(settings.volume(), settings.boostDb());
        volumePct = settings.volume();
        EchoCanceller e = aec;
        if (e != null) e.setBypass(!settings.echo());
        SpeechChain c = chain;
        if (c != null) { c.setOn(settings.echo()); c.setVolume(settings.volume(), settings.boostDb()); }
        rules.setMaxSec(settings.maxSec());
        rules.setStopKmh(settings.stopKmh());
        Session now = session;
        if (now != null && now.music != null) now.music.set(settings.musicVolume(), settings.insideVolume(), settings.inStep(), settings.trimMs());
        if (rules.active()) drive();        // (a lower speed set while it plays counts at once)
        rules.setMicAllowed(micPermission());
        String t = settings.testHost();
        clusterHost = t.isEmpty() ? ClusterScript.HOST + ":" + ClusterScript.PORT : t;
    }

    public boolean micPermission() { return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }

    @Override public void log(String text) { AppLog.write(PART, text); }

    // ---------------------------------------------------------------- a talk

    private static final class Session {
        final int id;
        final ClusterScript.Options o = new ClusterScript.Options();
        volatile boolean ending;
        volatile String endWhy = "";
        volatile String failure;
        Ssh ssh;
        Ssh.Channel stream;
        AudioRecord rec;
        Thread mic, sender;
        EchoCanceller aec;
        boolean clusterTouched;
        final ArrayBlockingQueue<Block> queue = new ArrayBlockingQueue<>(QUEUE_BLOCKS);
        SpeechChain chain;
        // 0.8.2: microphone samples read so far; at each write: that less the samples sent (median = the head unit's queue)
        volatile long micRead;
        final double[] offsets = new double[257];
        int offsetN;
        double pathSum;
        volatile long sent, dropped, blocks;
        volatile float inDb = -90, outDb = -90, limitDb;
        volatile long liveAt;
        // 0.8.x: the cluster's device, from the heartbeat: frames played, and the latency sent -> played
        /** 0.11.0: what plays ("mic", "car", "both"), and the car's sound. */
        String what = SpeakerSettings.MIC;
        Intent projectionAnswer;
        android.media.projection.MediaProjection projection;
        volatile MusicStream music;
        volatile long hwPtr = -1;
        volatile float pathMs = -1, pathMinMs = 1e9f, pathMaxMs = -1;
        volatile int pathReads;
        volatile String pcmState = "";
        // 0.8.x: the echo measurement (level > 0): the sweep instead of the microphone, both recorded
        int measure;
        short[] measureSignal, measureMic, measureSent;
        volatile int measureMicLen, measureSentLen;
        Session(int id) { this.id = id; }
    }

    /** One block for the sender: the bytes, and for the speech chain the same at 16 kHz (null otherwise). */
    private static final class Block {
        final byte[] b;
        final float[] s16;
        Block(byte[] b, float[] s16) { this.b = b; this.s16 = s16; }
    }

    private static void offer(Session ss, Block k) {
        if (!ss.queue.offer(k)) { ss.queue.poll(); ss.queue.offer(k); ss.dropped++; }
    }

    /** The sender, after a write: the microphone's count against the samples sent. */
    private static void noteOffset(Session ss, long sentFrames) {
        ss.offsets[ss.offsetN % ss.offsets.length] = ss.micRead - sentFrames;
        ss.offsetN++;
    }

    private static double offsetMedian(Session ss) {
        int n = Math.min(ss.offsetN, ss.offsets.length);
        if (n == 0) return -1;
        double[] a = java.util.Arrays.copyOf(ss.offsets, n);
        java.util.Arrays.sort(a);
        return a[n / 2];
    }

    @Override public void begin() {
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000);
        final Session ss = new Session(++sessions);
        ss.o.maxSec = rules.maxSec();
        ss.o.bufferMs = settings.bufferMs();
        if (rules.music()) {
            ss.what = settings.what();
            ss.o.music = true;
            if (SpeakerSettings.CAR.equals(ss.what)) ss.o.bufferMs = Math.max(MUSIC_BUFFER_MS, ss.o.bufferMs);
            ss.projectionAnswer = projectionAnswer;
            pageOpen = true;
        }
        projectionAnswer = null;
        insideWhy = "";
        ss.o.stopAvas = settings.stopAvas();
        ss.measure = measureAsked;
        measureAsked = 0;
        session = ss;
        avasBefore = ""; avasAfter = ""; micText = "";
        Thread t = new Thread(() -> runSession(ss), "carkit-ls-" + ss.id);
        t.setDaemon(true);
        t.start();
    }

    @Override public void end(String why) {
        Session ss = session;
        if (ss == null) { handler.post(() -> rules.onEnded("", System.currentTimeMillis())); return; }
        synchronized (ss) { ss.ending = true; ss.endWhy = why; ss.notifyAll(); }
    }

    private void post(Session ss, Runnable r) { handler.post(() -> { if (session == ss) r.run(); }); }

    private void runSession(Session ss) {
        String how = "";
        try {
            ss.ssh = connect();
            if (ss.ending) return;
            post(ss, () -> rules.onStage("checking the cluster", System.currentTimeMillis()));
            if (!probedThisRun) {
                probe(ss.ssh);
                if (!probeMissing.isEmpty()) throw new IOException("the cluster lacks " + probeMissing);
            }
            if (ss.ending) return;
            if (ss.o.music) openCarSound(ss);
            if (!SpeakerSettings.CAR.equals(ss.what)) {
                post(ss, () -> rules.onStage("opening the microphone", System.currentTimeMillis()));
                openMic(ss);
                if (ss.o.music && ss.o.rate != SyncClock.RATE) throw new IOException("this microphone cannot be mixed with the car's sound (" + ss.o.rate + " Hz)");
            }
            if (ss.ending) return;
            post(ss, () -> rules.onStage("starting on the cluster", System.currentTimeMillis()));
            ss.clusterTouched = true;
            Ssh.Result r = ss.ssh.run(script.start(ss.o), null, 25_000);
            Map<String, String> p = ClusterScript.pairs(r.out);
            avasBefore = String.valueOf(p.get("avasBefore"));
            log("cluster start: " + oneLine(r.toString()));
            if (!r.out.contains("\nstarted") && !r.out.startsWith("started")) {
                String why = p.containsKey("missing") ? "the cluster lacks " + p.get("missing")
                        : "failed".equals(p.get("guard")) ? "the guard unit did not start (" + oneLine(String.valueOf(p.get("lines"))) + ")"
                        : "failed".equals(p.get("avasStop")) ? "AVAS (" + ClusterScript.AVAS + ") could not be paused"
                        : r.exit == null ? "the start did not finish in time" : "the start failed (exit " + r.exit + ")";
                throw new IOException(why);
            }
            if (ss.ending) return;
            ss.stream = ss.ssh.exec(script.stream(ss.o), 8000);
            if (ss.o.music) startCarSound(ss); else startAudio(ss);
            ss.liveAt = System.currentTimeMillis();
            log("live: " + ss.o.rate + " Hz to " + ss.o.device + ", cluster buffer " + ss.o.bufferMs + " ms, AVAS "
                    + (ss.o.stopAvas ? "paused (was " + avasBefore + ", now " + p.get("avasNow") + ")" : "left running (test mode)") + ", " + micText);
            post(ss, () -> rules.onLive(System.currentTimeMillis()));
            heartbeat(ss);
        } catch (IOException | RuntimeException e) {
            String why = e instanceof IOException ? e.getMessage() : e.toString();
            if (!ss.ending) {
                ss.failure = why;
                post(ss, () -> rules.onFailed(why, System.currentTimeMillis()));
            } else how = "(while stopping: " + why + ")";
        } finally {
            how = cleanup(ss) + (how.isEmpty() ? "" : " " + how);
            final String h = how;
            post(ss, () -> rules.onEnded(h, System.currentTimeMillis()));
        }
    }

    private void heartbeat(Session ss) throws IOException {
        int misses = 0;
        long lastLog = System.currentTimeMillis();
        while (true) {
            synchronized (ss) {
                if (ss.ending) return;
                try { ss.wait(1000); } catch (InterruptedException e) { return; }
                if (ss.ending) return;
            }
            // the stream closed from the cluster's side (aplay ended or was ended): its own words are the better reason
            if (ss.failure != null && ss.failure.startsWith("sending")) ss.stream.waitClosed(1000);
            if (ss.stream.isClosed()) {
                String err = oneLine(ss.stream.stderr());
                throw new IOException("the player on the cluster ended" + (err.isEmpty() ? "" : ": " + err) + " (exit " + ss.stream.exitStatus() + ")");
            }
            if (ss.failure != null) throw new IOException(ss.failure);
            long sentBefore = ss.sent, askedAt = System.nanoTime();
            Ssh.Result a = ss.ssh.run(script.alive(), null, 4000);
            // (the counters are the last thing the cluster reads before it answers)
            if (ss.music != null && a.exit != null) ss.music.heard(a.out, System.nanoTime() - 2_000_000L);
            int readsBefore = ss.pathReads;
            if (a.exit != null) pathLatency(ss, a.out, (sentBefore + ss.sent) / 8.0, (System.nanoTime() - askedAt) / 1e6);
            if (ss.chain != null && ss.pathReads > readsBefore) ss.chain.setClusterMs(ss.pathMs);
            if (a.exit == null) {
                if (++misses >= 3) throw new IOException("the cluster does not answer the heartbeat");
            } else if (!ClusterScript.aliveState(a.out).equals("active")) {
                throw new IOException("the guard on the cluster ended (" + oneLine(a.out + " " + a.err) + ")");
            } else misses = 0;
            long now = System.currentTimeMillis();
            if (now - lastLog >= 15_000) {
                lastLog = now;
                if (ss.music != null) log("live " + (now - ss.liveAt) / 1000 + " s: sent " + ss.sent / 1024 + " KB, " + ss.music.line() + (ss.chain == null ? "" : "; " + soundLine(ss)));
                else log("live " + (now - ss.liveAt) / 1000 + " s: sent " + ss.sent / 1024 + " KB, dropped " + ss.dropped + " blocks, microphone "
                        + Math.round(ss.inDb) + " dBFS, out " + Math.round(ss.outDb) + " dBFS, limiter " + Math.round(ss.limitDb * 10) / 10f + " dB; "
                        + pathLine(ss) + "; " + soundLine(ss));
            }
        }
    }

    /**
     * 0.8.x: how late the sound comes out of the cluster's device: the frames sent so far (the middle of the
     * heartbeat's round trip) less the frames the device has played (hw_ptr). It includes the network, the SSH
     * channel, aplay and the device's buffer; not the air and the microphone (the echo measurement has those).
     */
    private static void pathLatency(Session ss, String out, double sentFrames, double rttMs) {
        long hw = ClusterScript.pcmField(out, "hw_ptr");
        String st = ClusterScript.pcmText(out, "state");
        if (!st.isEmpty()) ss.pcmState = st;
        if (hw < 0 || sentFrames <= 0) return;
        ss.hwPtr = hw;
        float ms = (float) ((sentFrames - hw) * 1000.0 / ss.o.rate);
        if (ms < -50 || ms > 5000) return;      // (a pointer that wrapped or restarted: not a latency)
        ss.pathMs = ms;
        ss.pathReads++;
        ss.pathSum += ms;
        if (ss.pathReads > 2) { ss.pathMinMs = Math.min(ss.pathMinMs, ms); ss.pathMaxMs = Math.max(ss.pathMaxMs, ms); }
    }

    static String pathLine(Session ss) {
        if (ss.pathReads == 0) return "cluster latency not known" + (ss.pcmState.isEmpty() ? "" : " (device " + ss.pcmState + ")");
        return "cluster latency " + Math.round(ss.pathMs) + " ms" + (ss.pathMaxMs >= 0 ? " (" + Math.round(ss.pathMinMs) + " to " + Math.round(ss.pathMaxMs) + ")" : "")
                + (ss.pcmState.isEmpty() || "RUNNING".equals(ss.pcmState) ? "" : ", device " + ss.pcmState);
    }

    /** 0.8.2: the speech chain's line (what it did since the last), or 0.6.8's echo canceller's. */
    private String soundLine(Session ss) {
        if (ss.chain == null) return echoLine(ss.aec);
        String t = ss.chain.takeLine();
        chainText = t;
        return t;
    }

    /** The echo canceller in one line, for the log. */
    static String echoLine(EchoCanceller e) {
        if (e == null) return "echo cancelling not started";
        if (!e.enabled()) return "echo cancelling off";
        float d = e.delayMs();
        return (e.bypassed() ? "echo cancelling switched off; " : "") + "echo " + (!e.found() || d < 0 ? "not heard (looking around " + Math.round(Math.max(0f, d)) + " ms)" : "at " + Math.round(d) + " ms")
                + ", filter " + (e.adapted() ? "-" + Math.round(e.erleDb()) + " dB" : "learning") + ", suppressor -" + Math.round(e.suppressDb())
                + " dB, moved " + e.moves() + "x";
    }

    /** Microphone off, the stream ended, the guard stopped (AVAS back), the connection closed. Says how it went. */
    private String cleanup(Session ss) {
        synchronized (ss) { ss.ending = true; ss.notifyAll(); }
        stopAudio(ss);
        talkEndAt = System.currentTimeMillis();
        if (ss.liveAt > 0) log("latency at the end: " + pathLine(ss));
        if (ss.music != null && ss.liveAt > 0) log("the car's sound at the end: " + ss.music.line());
        if (ss.measure > 0 && ss.liveAt > 0) finishMeasurement(ss);
        else if (ss.chain != null && ss.liveAt > 0) log("sound at the end: " + soundLine(ss));
        else if (ss.aec != null && ss.aec.enabled() && ss.liveAt > 0) {
            log("echo at the end: " + echoLine(ss.aec));
            int d = ss.aec.delaySamples();
            if (d > 0 && ss.aec.found()) settings.setEchoDelayMs(Math.round(d * 1000f / ss.aec.rate));
        }
        // The stream stays open until the stop has run: closed first, the guard would see "the stream ended" and give
        // AVAS back itself, and the stop could no longer tell whether AVAS was owed.
        String how = "";
        if (ss.clusterTouched) {
            Ssh.Result r = null;
            String err = "";
            try {
                if (ss.ssh != null && ss.ssh.isOpen()) r = ss.ssh.run(script.stop(), null, 20_000);
                if (r != null && r.exit == null) err = "no answer within 20 s";
            } catch (IOException e) { err = e.getMessage(); }
            closeStream(ss);
            if (r == null || r.exit == null) {
                // the connection broke: once more on a new one
                try (Ssh fresh = connect()) {
                    r = fresh.run(script.stop(), null, 20_000);
                    if (r.exit == null) err = "no answer within 20 s";
                } catch (IOException e) { err = e.getMessage(); }
            }
            if (r != null && r.exit != null) {
                Map<String, String> p = ClusterScript.pairs(r.out);
                avasAfter = String.valueOf(p.get("avasAfter"));
                boolean paused = ss.o.stopAvas && "active".equals(avasBefore);
                how = "cluster stopped, AVAS " + avasAfter + ("1".equals(p.get("owed")) ? " (given back)"
                        : paused && "active".equals(avasAfter) ? " (given back by the cluster's guard)" : " (was not paused)");
                log("cluster stop: " + oneLine(r.toString()));
                if ("1".equals(p.get("owed")) && !"active".equals(avasAfter)) log("WARNING: AVAS (" + ClusterScript.AVAS + ") is " + avasAfter + " after the stop");
            } else {
                avasAfter = "unknown";
                how = "the cluster could not be reached to stop (" + err + "): its guard gives AVAS back by itself within "
                        + ClusterScript.STALE_SEC + " s of the last heartbeat";
                log("WARNING: " + how);
            }
        }
        closeStream(ss);
        if (ss.ssh != null) ss.ssh.close();
        return how;
    }

    private static void closeStream(Session ss) {
        if (ss.stream == null || ss.stream.isClosed()) { if (ss.stream != null) ss.stream.close(); return; }
        try { ss.stream.eof(); } catch (IOException ignored) { }
        ss.stream.close();
    }

    // ---------------------------------------------------------------- the microphone

    private void openMic(Session ss) throws IOException {
        int source = SpeakerSettings.sourceId(settings.source());
        AudioRecord rec = null;
        int rate = 0;
        for (int r : new int[] { 48000, 44100, 32000, 16000 }) {
            int min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) continue;
            try {
                AudioRecord a = new AudioRecord(source, r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, r * 2 / 5));
                if (a.getState() == AudioRecord.STATE_INITIALIZED) { rec = a; rate = r; break; }
                a.release();
            } catch (RuntimeException e) {
                lastNote = "microphone at " + r + " Hz: " + e;
            }
        }
        if (rec == null) throw new IOException("the microphone could not be opened (source " + settings.source() + ")" + (micPermission() ? "" : ": no permission"));
        String want = settings.input();
        String chosen = "Android's choice";
        if (!want.isEmpty()) {
            for (AudioDeviceInfo d : inputs()) {
                if (key(d).equals(want)) { rec.setPreferredDevice(d); chosen = label(d); break; }
            }
            if ("Android's choice".equals(chosen)) chosen = "Android's choice (the chosen input " + want + " is not there)";
        }
        ss.rec = rec;
        ss.o.rate = rate;
        micText = "microphone " + settings.source() + " at " + rate + " Hz, input " + chosen;
    }

    /** The echo canceller for this talk: the one kept, or a new one for another rate (it starts at the last delay). */
    private EchoCanceller echoFor(Session ss) {
        int rate = ss.o.rate;
        EchoCanceller e = aec;
        if (e == null || e.rate != rate) {
            e = new EchoCanceller(rate);
            int ms = settings.echoDelayMs();
            // before it is found: where it was last time, or the cluster's buffer and a little (network, air, microphone)
            e.assumeDelay((ms > 0 ? ms : ss.o.bufferMs + 60) * rate / 1000);
            aec = e;
        }
        e.startSession();
        e.setEnabled(true);
        e.setBypass(!settings.echo());       // (the switch works during a talk too: it goes on listening)
        // the player starts when its buffer is full: no echo comes back sooner than that
        e.setMinDelay(Math.max(20, ss.o.bufferMs - 20) * rate / 1000);
        // and not much later: the buffer, the network and the air take at most a few hundred ms more
        e.setMaxDelay(Math.min(1000, ss.o.bufferMs + 400) * rate / 1000);
        return e;
    }

    /** 0.8.2: the speech chain (kept between talks), with the way back measured on this car or the one in assets. */
    private SpeechChain chainFor(Session ss) {
        SpeechChain c = chain;
        if (c == null) {
            c = new SpeechChain(20f);
            EchoModel m = loadModel();
            if (m == null) m = defaultModel();
            if (m != null) {
                boolean own = settings.source().equals(m.source);
                c.setModel(m, own);
                log("way back: " + (m.when.isEmpty() ? "measured" : m.when) + " (" + m.source + "), delay " + Math.round(m.delay48 / 48) + " ms"
                        + (own ? "" : "; the microphone source differs (" + settings.source() + "), so its response is learnt afresh"));
            } else log("way back: no measurement could be read: the canceller learns it");
            chain = c;
        }
        c.setOn(settings.echo());
        c.setVolume(settings.volume(), settings.boostDb());
        c.startSession();
        return c;
    }

    private java.io.File modelFile() { return new java.io.File(new java.io.File(context.getFilesDir(), "speaker"), "echo-model.txt"); }

    private EchoModel loadModel() {
        java.io.File f = modelFile();
        if (!f.isFile()) return null;
        try { return EchoModel.parse(new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8)); }
        catch (IOException | RuntimeException e) { log("way back: " + f + " could not be read: " + e); return null; }
    }

    private EchoModel defaultModel() {
        try (java.io.InputStream in = context.getAssets().open("speaker/echo-model-default.txt")) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return EchoModel.parse(b.toString("UTF-8"));
        } catch (IOException | RuntimeException e) { log("way back: the default could not be read: " + e); return null; }
    }

    private void startAudio(Session ss) throws IOException {
        if (ss.measure > 0) { startMeasurement(ss); return; }
        if (ss.o.rate == SpeechChain.RATE * 3) { startChain(ss); return; }
        final Gain gain = new Gain(ss.o.rate);
        final AudioRecord rec = ss.rec;
        final EchoCanceller echo = echoFor(ss);
        ss.aec = echo;
        try { rec.startRecording(); } catch (IllegalStateException e) { throw new IOException("the microphone could not start: " + e.getMessage()); }
        if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("the microphone did not start (another app may be using it)");
        AudioDeviceInfo routed = rec.getRoutedDevice();
        if (routed != null) micText += ", routed to " + label(routed);
        ss.mic = new Thread(() -> {
            short[] buf = new short[ss.o.rate / 100], clean = new short[buf.length];
            while (!ss.ending) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) { if (!ss.ending) ss.failure = "the microphone stopped (error " + n + ")"; break; }
                if (n == 0) continue;
                byte[] out = new byte[n * 4];
                echo.process(buf, n, clean);         // 0.6.8: the outside speaker's echo out (unchanged when switched off)
                gain.setVolume(volumePct);
                gain.process(clean, n, factor, out);
                ss.inDb = gain.inputDb(); ss.outDb = gain.outputDb(); ss.limitDb = gain.limitingDb();
                ss.blocks++;
                offer(ss, new Block(out, null));
            }
        }, "carkit-ls-mic");
        ss.sender = new Thread(() -> {
            try {
                while (!ss.ending) {
                    Block k = ss.queue.poll(200, TimeUnit.MILLISECONDS);
                    if (k == null) continue;
                    byte[] b = k.b;
                    ss.stream.write(b, 0, b.length);
                    echo.pushReferenceStereo(b, b.length);     // 0.6.8: exactly what was sent, for the echo canceller
                    ss.sent += b.length;
                }
            } catch (IOException e) {
                if (!ss.ending) ss.failure = "sending to the cluster failed: " + e.getMessage();
            } catch (InterruptedException ignored) { }
        }, "carkit-ls-send");
        ss.mic.setDaemon(true);
        ss.sender.setDaemon(true);
        ss.mic.start();
        ss.sender.start();
    }

    /** 0.8.2: the microphone through the speech chain, 8 ms at a time; each block sent is given back to it. */
    private void startChain(Session ss) throws IOException {
        final AudioRecord rec = ss.rec;
        final SpeechChain c = chainFor(ss);
        ss.chain = c;
        try { rec.startRecording(); } catch (IllegalStateException e) { throw new IOException("the microphone could not start: " + e.getMessage()); }
        if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("the microphone did not start (another app may be using it)");
        AudioDeviceInfo routed = rec.getRoutedDevice();
        if (routed != null) micText += ", routed to " + label(routed);
        ss.mic = new Thread(() -> {
            short[] buf = new short[SpeechChain.IN];
            int fill = 0;
            while (!ss.ending) {
                int n = rec.read(buf, fill, buf.length - fill);
                if (n < 0) { if (!ss.ending) ss.failure = "the microphone stopped (error " + n + ")"; break; }
                if (n == 0) continue;
                fill += n;
                ss.micRead += n;
                if (fill < buf.length) continue;
                fill = 0;
                byte[] out = new byte[SpeechChain.OUT_BYTES];
                float[] s16 = new float[SpeechChain.BLOCK];
                c.process(buf, out, s16);
                int pi = 0, po = 0;
                for (short v : buf) pi = Math.max(pi, Math.abs((int) v));
                for (float v : s16) po = Math.max(po, (int) Math.abs(v));
                ss.inDb = Gain.db(pi); ss.outDb = Gain.db(po); ss.limitDb = c.reductionNowDb();
                ss.blocks++;
                offer(ss, new Block(out, s16));
            }
        }, "carkit-ls-mic");
        ss.sender = new Thread(() -> {
            long frames = 0;
            try {
                while (!ss.ending) {
                    Block k = ss.queue.poll(200, TimeUnit.MILLISECONDS);
                    if (k == null) continue;
                    ss.stream.write(k.b, 0, k.b.length);
                    c.sent(k.s16, SpeechChain.BLOCK, ss.micRead);
                    frames += k.b.length / 4;
                    noteOffset(ss, frames);
                    ss.sent += k.b.length;
                }
            } catch (IOException e) {
                if (!ss.ending) ss.failure = "sending to the cluster failed: " + e.getMessage();
            } catch (InterruptedException ignored) { }
        }, "carkit-ls-send");
        ss.mic.setDaemon(true);
        ss.sender.setDaemon(true);
        ss.mic.start();
        ss.sender.start();
    }

    // ---------------------------------------------------------------- 0.8.x: the echo measurement

    /** The sweep instead of the microphone; the microphone and what was sent are recorded; it ends by itself. */
    private void startMeasurement(Session ss) throws IOException {
        final AudioRecord rec = ss.rec;
        final EchoPath path = new EchoPath(ss.o.rate);
        ss.measureSignal = path.signal(ss.measure);
        int total = ss.measureSignal.length;
        ss.measureMic = new short[total + ss.o.rate];
        ss.measureSent = new short[total + ss.o.rate];
        try { rec.startRecording(); } catch (IllegalStateException e) { throw new IOException("the microphone could not start: " + e.getMessage()); }
        if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("the microphone did not start (another app may be using it)");
        AudioDeviceInfo routed = rec.getRoutedDevice();
        if (routed != null) micText += ", routed to " + label(routed);
        ss.mic = new Thread(() -> {
            short[] buf = new short[ss.o.rate == SpeechChain.RATE * 3 ? SpeechChain.IN : ss.o.rate / 100];     // as a talk sends
            int played = 0;
            boolean asked = false;
            while (!ss.ending) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) { if (!ss.ending) ss.failure = "the microphone stopped (error " + n + ")"; break; }
                if (n == 0) continue;
                ss.micRead += n;
                int at = ss.measureMicLen, take = Math.min(n, ss.measureMic.length - at);
                if (take > 0) { System.arraycopy(buf, 0, ss.measureMic, at, take); ss.measureMicLen = at + take; }
                long sum = 0; int peak = 0;
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs((int) buf[i]));
                ss.inDb = Gain.db(peak);
                byte[] out = new byte[n * 4];
                int op = 0;
                for (int i = 0; i < n; i++) {
                    int s = played < total ? ss.measureSignal[played] : 0;
                    played++;
                    op = Math.max(op, Math.abs(s));
                    out[i * 4] = (byte) s; out[i * 4 + 1] = (byte) (s >> 8); out[i * 4 + 2] = (byte) s; out[i * 4 + 3] = (byte) (s >> 8);
                }
                ss.outDb = Gain.db(op);
                ss.blocks++;
                offer(ss, new Block(out, null));
                if (played >= total && ss.measureMicLen >= ss.measureMic.length - n && !asked) {
                    asked = true;
                    post(ss, () -> rules.talk(false, System.currentTimeMillis(), "the measurement is done"));
                }
            }
        }, "carkit-ls-mic");
        ss.sender = new Thread(() -> {
            try {
                long sentFrames = 0;
                while (!ss.ending) {
                    Block k = ss.queue.poll(200, TimeUnit.MILLISECONDS);
                    if (k == null) continue;
                    byte[] b = k.b;
                    ss.stream.write(b, 0, b.length);
                    sentFrames += b.length / 4;
                    noteOffset(ss, sentFrames);
                    int frames = b.length / 4, at = ss.measureSentLen, take = Math.min(frames, ss.measureSent.length - at);
                    for (int i = 0; i < take; i++) ss.measureSent[at + i] = (short) ((b[i * 4] & 255) | (b[i * 4 + 1] << 8));
                    if (take > 0) ss.measureSentLen = at + take;
                    ss.sent += b.length;
                }
            } catch (IOException e) {
                if (!ss.ending) ss.failure = "sending to the cluster failed: " + e.getMessage();
            } catch (InterruptedException ignored) { }
        }, "carkit-ls-send");
        ss.mic.setDaemon(true);
        ss.sender.setDaemon(true);
        ss.mic.start();
        ss.sender.start();
    }

    /** Compares what was sent with what was heard, logs it, keeps the delay, writes the recordings to files/speaker. */
    private void finishMeasurement(Session ss) {
        EchoPath path = new EchoPath(ss.o.rate);
        EchoPath.Result r = path.analyse(ss.measureSent, ss.measureSentLen, ss.measureMic, ss.measureMicLen, 20, 1500);
        measureText = r.line();
        measureAt = System.currentTimeMillis();
        log("echo measurement (sweep " + Math.round(Gain.db(ss.measure)) + " dBFS, sent " + ss.measureSentLen + ", heard " + ss.measureMicLen
                + ", dropped " + ss.dropped + "): " + measureText);
        if (r.ok && r.peakDb >= 15) {
            settings.setEchoDelayMs((int) Math.round(r.delayMs));
            // 0.8.2: the way back for the speech chain, with the parts of the delay that move (the head unit's queue,
            // the cluster's latency) as they were now, so that a talk can follow them
            if (ss.o.rate == SpeechChain.RATE * 3 && r.ir != null) {
                double off = offsetMedian(ss), cl = ss.pathReads > 0 ? ss.pathSum / ss.pathReads * 48.0 : -1;
                if (off >= 0 && cl > 0) {
                    String when = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(new java.util.Date(measureAt));
                    EchoModel m = EchoModel.from(r, off, cl, settings.source(), when);
                    try {
                        java.io.File f = modelFile();
                        java.io.File d = f.getParentFile();
                        if (d != null && !d.isDirectory() && !d.mkdirs()) throw new IOException("no folder " + d);
                        java.nio.file.Files.write(f.toPath(), m.toText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        SpeechChain c = chain;
                        if (c != null) c.setModel(m, true);
                        log("way back kept: head unit " + Math.round(off / 48) + " ms, cluster " + Math.round(cl / 48) + " ms, the rest (air, microphone) "
                                + Math.round(m.acoustic48() / 48) + " ms");
                    } catch (IOException | RuntimeException e) { log("way back: could not be kept: " + e); }
                } else log("way back not kept: the head unit's queue or the cluster's latency was not known");
            }
        }
        try {
            java.io.File dir = context.getExternalFilesDir("speaker");
            if (dir == null) dir = new java.io.File(context.getFilesDir(), "speaker");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no folder " + dir);
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date(measureAt));
            writePcm(new java.io.File(dir, "measure-" + stamp + "-mic.pcm"), ss.measureMic, ss.measureMicLen);
            writePcm(new java.io.File(dir, "measure-" + stamp + "-sent.pcm"), ss.measureSent, ss.measureSentLen);
            try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(new java.io.File(dir, "measure-" + stamp + ".txt")), "UTF-8")) {
                w.write("rate " + ss.o.rate + "\n" + measureText + "\n" + pathLine(ss) + "\nir from lag " + r.irStart + ":\n");
                if (r.ir != null) for (float v : r.ir) w.write(v + "\n");
            }
            log("echo measurement: written to " + dir + " (measure-" + stamp + "-*)");
        } catch (IOException | RuntimeException e) {
            log("echo measurement: the recordings could not be written: " + e);
        }
    }

    private static void writePcm(java.io.File f, short[] x, int len) throws IOException {
        byte[] b = new byte[len * 2];
        for (int i = 0; i < len; i++) { b[2 * i] = (byte) x[i]; b[2 * i + 1] = (byte) (x[i] >> 8); }
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(b); }
    }

    // ---------------------------------------------------------------- 0.11.0: the car's sound

    private volatile boolean pageOpen;

    /** Android's permission to copy the other apps' sound, from the answer to its question. */
    private void openCarSound(Session ss) throws IOException {
        if (android.os.Build.VERSION.SDK_INT < 29) throw new IOException("this Android cannot copy the car's sound (10 or later can)");
        if (ss.projectionAnswer == null) throw new IOException("Android was not asked for the car's sound: start it with the button on the Loudspeaker page");
        android.media.projection.MediaProjectionManager m = context.getSystemService(android.media.projection.MediaProjectionManager.class);
        try { ss.projection = m == null ? null : m.getMediaProjection(android.app.Activity.RESULT_OK, ss.projectionAnswer); }
        catch (RuntimeException e) { throw new IOException("Android does not give the car's sound: " + e.getMessage()); }
        ss.projectionAnswer = null;
        if (ss.projection == null) throw new IOException("Android does not give the car's sound");
        ss.projection.registerCallback(new android.media.projection.MediaProjection.Callback() {
            @Override public void onStop() { if (!ss.ending && ss.failure == null) ss.failure = "Android ended the copying of the car's sound"; }
        }, handler);
        ss.o.rate = SyncClock.RATE;
    }

    private void startCarSound(Session ss) throws IOException {
        SpeechChain c = null;
        if (ss.rec != null) { c = chainFor(ss); ss.chain = c; }
        MusicStream m = new MusicStream(ss.projection, c, ss.rec, new MusicStream.Out() {
            @Override public void write(byte[] b, int len) throws IOException { ss.stream.write(b, 0, len); ss.sent += len; }
            @Override public void failed(String why) { if (ss.failure == null) ss.failure = why; }
            @Override public void log(String text) { SpeakerModule.this.log(text); }
        });
        m.set(settings.musicVolume(), settings.insideVolume(), settings.inStep(), settings.trimMs());
        m.microphone(pageOpen);
        ss.music = m;
        micText = (ss.rec == null ? "" : micText + ", and ") + "the car's sound";
        m.start();
        handler.post(() -> reachInside(ss));
    }

    /** The helper that turns the other apps down inside (as root): through the head unit's own ADB, opened for a moment. */
    private void reachInside(Session ss) {
        if (ss.ending || ss.music == null) return;
        if (adb == null) { insideWhy = "no ADB"; return; }
        final dev.ex5.carkit.adb.AdbLoans.Loan loan = adb.borrowAdb("the Loudspeaker, for the volume inside");
        if (loan == null) { insideWhy = "Carkit has no permission to open the head unit's ADB for a moment"; log("inside: " + insideWhy); return; }
        final Object[] at = adbAt();
        Thread t = new Thread(() -> {
            String why = "";
            try {
                InsideLink l = InsideLink.start(context, (String) at[0], (Integer) at[1]);
                boolean late;
                synchronized (ss) { late = ss.ending; if (late) l.close(); else ss.music.link(l); }
                if (!late) log("inside: the helper runs");
            } catch (dev.ex5.carkit.aaunlock.AdbLocal.AuthRefused e) { why = "the head unit's ADB does not know Carkit's key"; }
            catch (IOException | RuntimeException e) { why = String.valueOf(e.getMessage()); }
            final String w = why;
            if (!w.isEmpty()) log("inside: not reached, the car's own volume stays: " + w);
            handler.post(() -> { insideWhy = w; adb.giveBackAdb(loan, "the Loudspeaker"); });
        }, "carkit-ls-helper");
        t.setDaemon(true);
        t.start();
    }

    /** Host and port of the head unit's adbd (the emulator tests name another: "host:port"). */
    private Object[] adbAt() {
        String test = new dev.ex5.carkit.look.LookSettings(context).testAdb();
        int colon = test.lastIndexOf(':');
        return colon > 0 ? new Object[] { test.substring(0, colon), Integer.parseInt(test.substring(colon + 1)) } : new Object[] { "127.0.0.1", adb.adbdPort() };
    }

    /** Does Android ask each time before Carkit may copy the sound? (Its own setting, "project media".) */
    public static boolean asksEachTime(Context c) {
        try {
            android.app.AppOpsManager m = c.getSystemService(android.app.AppOpsManager.class);
            return m == null || m.checkOpNoThrow("android:project_media", android.os.Process.myUid(), c.getPackageName()) != android.app.AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) { return true; }
    }

    private void askEachTime(boolean ask) {
        final dev.ex5.carkit.adb.AdbLoans.Loan loan = adb == null ? null : adb.borrowAdb("Android's question before the car's sound");
        if (loan == null) { askText = "Carkit has no permission to open the head unit's ADB for a moment"; return; }
        askText = "…";
        final Object[] at = adbAt();
        Thread t = new Thread(() -> {
            String why = "";
            try {
                String said = InsideLink.shell(context, (String) at[0], (Integer) at[1], "appops set --user " + android.os.Process.myUid() / 100000 + " " + context.getPackageName()
                        + " PROJECT_MEDIA " + (ask ? "default" : "allow") + " 2>&1");
                if (asksEachTime(context) != ask) why = "not accepted" + (said.isEmpty() ? "" : ": " + oneLine(said));
            } catch (dev.ex5.carkit.aaunlock.AdbLocal.AuthRefused e) { why = "the head unit's ADB does not know Carkit's key"; }
            catch (IOException | RuntimeException e) { why = String.valueOf(e.getMessage()); }
            final String w = why;
            log("Android's question before the car's sound: " + (w.isEmpty() ? ask ? "asked each time" : "no longer asked" : "not changed: " + w));
            handler.post(() -> { askText = w; adb.giveBackAdb(loan, "Android's question"); });
        }, "carkit-ls-ask");
        t.setDaemon(true);
        t.start();
    }

    private void stopAudio(Session ss) {
        MusicStream m;
        synchronized (ss) { m = ss.music; }     // (reachInside hands its helper over under the same lock)
        if (m != null) m.stop();
        if (ss.projection != null) { try { ss.projection.stop(); } catch (RuntimeException ignored) { } ss.projection = null; }
        if (ss.rec != null) {
            try { ss.rec.stop(); } catch (IllegalStateException ignored) { }
        }
        join(ss.mic);
        join(ss.sender);
        if (ss.rec != null) { ss.rec.release(); ss.rec = null; }
        ss.queue.clear();
    }

    private static void join(Thread t) {
        if (t == null) return;
        try { t.join(2000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** The head unit's audio inputs, as Android lists them. */
    public List<AudioDeviceInfo> inputs() {
        List<AudioDeviceInfo> l = new ArrayList<>();
        AudioManager am = context.getSystemService(AudioManager.class);
        if (am == null) return l;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) l.add(d);
        return l;
    }

    public static String key(AudioDeviceInfo d) { return d.getType() + ":" + d.getAddress() + ":" + d.getProductName(); }

    public static String label(AudioDeviceInfo d) {
        String type;
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: type = "built-in mic"; break;
            case AudioDeviceInfo.TYPE_BUS: type = "bus"; break;
            case AudioDeviceInfo.TYPE_TELEPHONY: type = "telephony"; break;
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: type = "Bluetooth headset"; break;
            case AudioDeviceInfo.TYPE_USB_DEVICE: type = "USB"; break;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: type = "wired headset"; break;
            case AudioDeviceInfo.TYPE_FM_TUNER: type = "FM tuner"; break;
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: type = "remote submix"; break;
            default: type = "type " + d.getType();
        }
        String addr = d.getAddress();
        return d.getProductName() + " (" + type + (addr == null || addr.isEmpty() ? "" : ", " + addr) + ")";
    }

    /**
     * A microphone a person would choose (0.6.8): built-in, USB, headset, Bluetooth. Not the other inputs Android lists
     * on this car: the CarPlay uplink buses (the phone's side of a call), the FM tuner, the remote submix (seen on the
     * car: Built-In Mic is the only microphone).
     */
    public static boolean isMic(AudioDeviceInfo d) {
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: case AudioDeviceInfo.TYPE_USB_DEVICE: case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: case 26 /* TYPE_BLE_HEADSET */:
                return true;
            default: return false;
        }
    }

    /** The microphone's name for a person: "Built-in microphone", "Rode NT-USB (USB)", … */
    public static String plainName(AudioDeviceInfo d) {
        String p = String.valueOf(d.getProductName()).trim();
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "Built-in microphone";
            case AudioDeviceInfo.TYPE_USB_DEVICE: case AudioDeviceInfo.TYPE_USB_HEADSET: return (p.isEmpty() ? "USB microphone" : p + " (USB)");
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "Headset microphone";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: case 26: return (p.isEmpty() ? "Bluetooth headset" : p + " (Bluetooth)");
            default: return label(d);
        }
    }

    // ---------------------------------------------------------------- the cluster

    private Ssh connect() throws IOException {
        String host = ClusterScript.HOST;
        int port = ClusterScript.PORT;
        String t = settings.testHost();
        if (!t.isEmpty()) {
            int c = t.lastIndexOf(':');
            host = c > 0 ? t.substring(0, c) : t;
            try { port = c > 0 ? Integer.parseInt(t.substring(c + 1)) : 22; } catch (NumberFormatException e) { port = 22; }
        }
        Ssh s = Ssh.connect(host, port, ClusterScript.USER, ClusterScript.PASSWORD, CONNECT_MS, "Carkit_" + BuildConfig.VERSION_NAME, this::log);
        server = s.serverVersion + "; " + s.agreed + "; login " + s.authMethod;
        log("connected to the cluster " + host + ":" + port + ": " + server);
        String known = settings.hostKey();
        if (known.isEmpty()) settings.setHostKey(s.hostKeyFingerprint);
        else if (!known.equals(s.hostKeyFingerprint)) {
            log("NOTE: the cluster's SSH host key changed (was " + known + "; not checked, as Custom Profiles does not check it either)");
            settings.setHostKey(s.hostKeyFingerprint);
        }
        return s;
    }

    private void probe(Ssh ssh) throws IOException {
        Ssh.Result r = ssh.run(script.probe(), null, 10_000);
        Map<String, String> p = ClusterScript.pairs(r.out);
        lastProbe = ClusterScript.probeSummary(p);
        probeMissing = ClusterScript.probeMissing(p);
        probeAt = System.currentTimeMillis();
        probedThisRun = true;
        log("cluster: " + lastProbe + "; systemd " + p.get("systemd") + "; " + p.get("uname"));
        for (String line : r.out.split("\n")) if (!line.trim().isEmpty()) log("cluster probe | " + line.trim());
        if (!r.err.trim().isEmpty()) log("cluster probe (errors) | " + oneLine(r.err));
    }

    /** "Check the cluster" (probe) or "Give AVAS back now" (the stop command), on a thread of its own. */
    private void sideJob(boolean probe) {
        if (rules.busy()) { log((probe ? "check" : "give AVAS back") + " refused: a talk is running"); return; }
        if (side != null) return;
        check = "running";
        checkKind = probe ? "test" : "restore";
        checkText = probe ? "Testing…" : "Turning the warning sound back on…";
        Thread t = new Thread(() -> {
            String text;
            boolean ok = false;
            try (Ssh ssh = connect()) {
                if (probe) {
                    probe(ssh);
                    text = probeMissing.isEmpty() ? "OK: the outside speaker is ready" : "The driver display lacks what a talk needs (" + probeMissing + ")";
                    ok = probeMissing.isEmpty();
                } else {
                    Ssh.Result r = ssh.run(script.stop(), null, 20_000);
                    Map<String, String> p = ClusterScript.pairs(r.out);
                    avasAfter = String.valueOf(p.get("avasAfter"));
                    log("give AVAS back: " + oneLine(r.toString()));
                    boolean owed = "1".equals(p.get("owed"));
                    text = "active".equals(avasAfter) ? (owed ? "The warning sound is on again" : "The warning sound is on (Carkit had not paused it)")
                            : "The warning sound is " + avasAfter + (owed ? " (Carkit tried to start it again)" : " (Carkit had not paused it)");
                    ok = r.exit != null;
                }
            } catch (IOException | RuntimeException e) {
                text = "Couldn't reach the driver display (" + (e instanceof IOException ? e.getMessage() : e.toString()) + ")";
                log((probe ? "check" : "give AVAS back") + ": " + text);
            }
            final String tx = text;
            final boolean good = ok;
            handler.post(() -> { check = good ? "ok" : "failed"; checkText = tx; checkAt = System.currentTimeMillis(); side = null; });
        }, "carkit-ls-check");
        side = t;
        t.setDaemon(true);
        t.start();
    }

    static String oneLine(String s) { return s == null ? "" : s.trim().replaceAll("\\s*\\n\\s*", " | "); }

    // ---------------------------------------------------------------- status

    public JSONObject statusJson() throws JSONException {
        long now = System.currentTimeMillis();
        SpeakerRules.Status st = rules.status();
        Session ss = session;
        boolean live = SpeakerRules.LIVE.equals(st.state);
        JSONObject o = new JSONObject();
        o.put("state", st.state);
        // 0.11.0: the car's sound, the speed it stops at
        MusicStream ms = live && ss != null ? ss.music : null;
        o.put("what", settings.what());
        o.put("playing", rules.active() ? ss == null ? settings.what() : ss.what : "");
        o.put("stopKmh", settings.stopKmh());
        o.put("musicVolume", settings.musicVolume());
        o.put("insideVolume", settings.insideVolume());
        o.put("inStep", settings.inStep());
        o.put("trimMs", settings.trimMs());
        o.put("asks", asksEachTime(context));
        o.put("askText", askText);
        o.put("insideWhy", insideWhy);
        o.put("carDb", ms != null ? Math.round(ms.inDb) : -90);
        o.put("carOutDb", ms != null ? Math.round(ms.outDb) : -90);
        o.put("carDelayMs", ms != null ? ms.delayMs() : -1);
        o.put("carInStep", ms != null && ms.inStep());
        o.put("carForbidden", ms != null && ms.forbidden());
        o.put("carMic", ms != null && ms.microphoneOn());
        o.put("carLine", ms != null ? ms.line() : "");
        o.put("stage", st.stage);
        o.put("since", st.since);
        o.put("secondsLeft", rules.secondsLeft(now));
        o.put("maxSec", rules.maxSec());
        o.put("allowed", rules.blockReason().isEmpty());
        o.put("blockReason", rules.blockReason());
        o.put("refused", st.refused);
        o.put("lastStop", st.lastStop);
        o.put("lastError", st.lastError);
        o.put("lastErrorAt", st.lastErrorAt);
        o.put("talks", st.talks);
        o.put("gear", st.gear);
        o.put("speedKmh", Float.isNaN(st.speedKmh) ? JSONObject.NULL : (Object) (double) (Math.round(st.speedKmh * 10) / 10.0));
        o.put("carKnown", st.carKnown);
        o.put("micPermission", micPermission());
        o.put("volume", settings.volume());
        o.put("boostDb", settings.boostDb());
        o.put("source", settings.source());
        o.put("input", settings.input());
        o.put("bufferMs", settings.bufferMs());
        o.put("stopAvas", settings.stopAvas());
        o.put("cluster", clusterHost);
        o.put("device", ClusterScript.DEVICE);
        o.put("server", server);
        o.put("hostKey", settings.hostKey());
        o.put("probe", lastProbe);
        o.put("probeMissing", probeMissing);
        o.put("probeAt", probeAt);
        o.put("check", check);
        o.put("checkText", checkText);
        o.put("checkKind", checkKind);      // which of the two: "test" or "restore"
        o.put("checkAt", checkAt);
        o.put("avasBefore", avasBefore);
        o.put("avasAfter", avasAfter);
        o.put("mic", micText);
        o.put("rate", ss != null ? ss.o.rate : 0);
        o.put("sentBytes", ss != null ? ss.sent : 0);
        o.put("dropped", ss != null ? ss.dropped : 0);
        o.put("blocks", ss != null ? ss.blocks : 0);
        o.put("inputDb", ms != null ? Math.round(ss.rec == null ? ms.inDb : ms.micDb) : live && ss != null ? Math.round(ss.inDb) : -90);
        o.put("outputDb", live && ss != null ? Math.round(ss.outDb) : -90);
        o.put("limitingDb", live && ss != null ? Math.round(ss.limitDb * 10) / 10.0 : 0);
        JSONArray in = new JSONArray();
        try {
            for (AudioDeviceInfo d : inputs()) in.put(new JSONObject().put("key", key(d)).put("label", label(d)).put("mic", isMic(d)).put("name", plainName(d)));
        } catch (RuntimeException ignored) { }
        o.put("inputs", in);
        // 0.6.8: the echo canceller
        EchoCanceller e = aec;
        o.put("echo", settings.echo());
        SpeechChain c = chain;
        if (c != null && c.model() != null) {
            // 0.8.2: the speech chain's view (the same names as 0.6.8's, so the panel and HA read them as before)
            o.put("echoDelayMs", c.delayMs() >= 0 ? (Object) Math.round(c.delayMs()) : (Object) settings.echoDelayMs());
            o.put("echoFound", true);
            o.put("echoFilterDb", c.cancellerInUse() ? Math.round(Math.max(0, c.cancellerHelpDb())) : 0);
            o.put("echoSuppressDb", Math.round(-c.worstCutDb()));
            o.put("echoText", chainText);
            o.put("processing", settings.echo());
            o.put("cancellerInUse", c.cancellerInUse());
            o.put("gainDb", Math.round(c.gainDb()));
            o.put("loopDb", Math.round(c.loopDb()));
            o.put("howls", c.howls());
            o.put("notches", c.notches());
            EchoModel m = c.model();
            o.put("wayBack", modelFile().isFile() ? "measured on this car " + m.when : "measured on an EX5 (not yet on this car)");
        } else {
            o.put("echoDelayMs", e != null && e.delayMs() >= 0 ? (Object) Math.round(e.delayMs()) : (Object) settings.echoDelayMs());
            o.put("echoFound", e != null && e.found());
            o.put("echoFilterDb", e != null && e.adapted() ? Math.round(e.erleDb()) : 0);
            o.put("echoSuppressDb", live && e != null ? Math.round(e.suppressDb()) : 0);
            o.put("echoText", live && ss != null ? echoLine(ss.aec) : "");
        }
        o.put("talkEndAt", talkEndAt);
        // the way back kept on this car outlives a restart of Carkit: when it was measured comes from its file
        java.io.File mf = modelFile();
        long kept = mf.isFile() ? mf.lastModified() : 0;
        o.put("measure", measureText);
        o.put("measureAt", measureAt > 0 ? measureAt : kept);
        if (!o.has("wayBack")) o.put("wayBack", kept > 0 ? "measured on this car " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(new java.util.Date(kept))
                : "measured on an EX5 (not yet on this car)");
        o.put("latencyMs", ss != null && ss.pathReads > 0 ? (Object) Math.round(ss.pathMs) : JSONObject.NULL);
        return o;
    }
}

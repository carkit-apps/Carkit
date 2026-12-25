package dev.ex5.carkit.speaker;

import android.annotation.TargetApi;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Process;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 0.11.0: the car's sound (music, video, games: what Android lets an app copy) on the speaker outside, alone or with the
 * microphone, and the same sound inside at the same moment.
 *
 *   other apps -> Android's playback capture -> one channel, stretched a little (SyncClock) -> volume, voice -> cluster
 *                                            -> InsideCopy: the same, as late as the outside
 *
 * Without the helper (InsideLink) the other apps simply go on inside: then the outside is later, and the inside volume
 * is the car's own.
 */
@TargetApi(29)
final class MusicStream {
    static final int BLOCK = SpeechChain.IN;

    /** The way to the cluster, and what went wrong. */
    interface Out {
        void write(byte[] b, int len) throws IOException;
        void failed(String why);
        void log(String text);
    }

    private final Out out;
    private final AudioRecord rec;
    private final SpeechChain voice;
    private final AudioRecord mic;
    private final MusicMix mix = new MusicMix();
    private final SyncClock clock = new SyncClock();
    private final SyncClock.Stretch stretch = new SyncClock.Stretch();
    private final ArrayBlockingQueue<Piece> queue = new ArrayBlockingQueue<>(24);
    private final ArrayBlockingQueue<byte[]> spoken = new ArrayBlockingQueue<>(4);
    private final InsideCopy copy = new InsideCopy();
    private Thread capture, sender, talker, follower;
    private volatile boolean ending;
    private volatile InsideLink link;
    private volatile boolean copying;
    // settings, changed while it plays
    private volatile float outside = 0.36f, inside = 1f;
    private volatile boolean sync = true, micOn = true;
    private volatile int trimMs;
    // what it does, for the page and the log
    volatile long sentFrames, dropped, micRead;
    volatile float inDb = -90, outDb = -90, micDb = -90;
    private volatile long soundAt, silentSince;
    private volatile double insideOff = Double.NaN;
    private int clockMoves, wrong;

    private static final class Piece {
        final byte[] b; final float[] ref; final double input;
        Piece(byte[] b, float[] ref, double input) { this.b = b; this.ref = ref; this.input = input; }
    }

    /** voice and mic: null for the car's sound alone. */
    MusicStream(MediaProjection p, SpeechChain voice, AudioRecord mic, Out out) throws IOException {
        this.out = out;
        this.voice = voice;
        this.mic = mic;
        AudioPlaybackCaptureConfiguration c = new AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).excludeUid(Process.myUid()).build();
        AudioRecord r;
        try {
            r = new AudioRecord.Builder().setAudioPlaybackCaptureConfig(c).setAudioFormat(new AudioFormat.Builder().setSampleRate(SyncClock.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(SyncClock.RATE / 5 * 4).build();
        } catch (RuntimeException e) { throw new IOException("Android does not hand over the car's sound: " + e.getMessage()); }
        rec = r;
    }

    void set(int outsidePct, int insidePct, boolean inStep, int trim) {
        outside = MusicMix.factor(outsidePct);
        inside = MusicMix.factor(insidePct);
        sync = inStep;
        trimMs = trim;
        copy.volume(inside);
    }

    /** The microphone's part of "Both": off while the page is closed. */
    void microphone(boolean on) {
        if (mic == null || on == micOn) return;
        micOn = on;
        out.log(on ? "the microphone is on again" : "the page was left: the microphone is off, the car's sound goes on");
    }
    boolean microphoneOn() { return mic != null && micOn; }

    void link(InsideLink l) { link = l; }

    void start() throws IOException {
        try { rec.startRecording(); } catch (IllegalStateException e) { throw new IOException("the car's sound could not be taken: " + e.getMessage()); }
        if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("the car's sound could not be taken");
        capture = thread(this::capture, "carkit-ls-capture");
        sender = thread(this::send, "carkit-ls-send");
        if (mic != null) talker = thread(this::talk, "carkit-ls-mic");
        follower = thread(this::follow, "carkit-ls-follow");
    }

    private static Thread thread(Runnable r, String name) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); return t; }

    private void capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] x = new short[BLOCK * 2];
        float[] mono = new float[BLOCK], fifo = new float[BLOCK * 3];
        int have = 0;
        while (!ending) {
            int n = 0;
            while (n < x.length && !ending) {
                int g = rec.read(x, n, x.length - n);
                if (g < 0) { if (!ending) out.failed("the car's sound stopped (error " + g + ")"); return; }
                n += g;
            }
            if (ending) return;
            long now = System.nanoTime();
            copy.push(x, BLOCK, now);
            int peak = mix.mono(x, BLOCK, mono);
            inDb = Gain.db(peak);
            if (peak > 8) { soundAt = now; silentSince = 0; } else if (silentSince == 0) silentSince = now;
            have = stretch.run(mono, BLOCK, clock.ratio(), fifo, have);
            while (have >= BLOCK) {
                byte[] b = new byte[BLOCK * 4];
                float[] ref = voice == null ? null : new float[SpeechChain.BLOCK];
                mix.mix(fifo, 0, BLOCK, outside, spoken.poll(), b, ref);
                have -= BLOCK;
                System.arraycopy(fifo, BLOCK, fifo, 0, have);
                int top = 0;
                for (int i = 0; i < b.length; i += 4) top = Math.max(top, Math.abs((b[i] & 255) | (b[i + 1] << 8)));
                outDb = Gain.db(top);
                Piece k = new Piece(b, ref, stretch.input() - have);
                if (!queue.offer(k)) { queue.poll(); queue.offer(k); dropped++; }
            }
        }
    }

    private void send() {
        long sent = 0;
        try {
            while (!ending) {
                Piece k = queue.poll(200, TimeUnit.MILLISECONDS);
                if (k == null) continue;
                out.write(k.b, k.b.length);
                sent += BLOCK;
                clock.sent(sent, k.input);
                if (voice != null) voice.sent(k.ref, SpeechChain.BLOCK, micRead);
                sentFrames = sent;
            }
        } catch (IOException e) {
            if (!ending) out.failed("sending to the cluster failed: " + e.getMessage());
        } catch (InterruptedException ignored) { }
    }

    private void talk() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] x = new short[BLOCK];
        boolean on = false;
        long offAt = 0, before = 0;
        while (!ending) {
            if (micOn != on) {
                try {
                    if (micOn) {
                        mic.startRecording();
                        // (the speech chain counts microphone samples against what was sent: the pause counts as if heard)
                        if (offAt != 0) micRead = before + (System.nanoTime() - offAt) * SyncClock.RATE / 1_000_000_000L;
                    } else { mic.stop(); offAt = System.nanoTime(); before = micRead; micDb = -90; spoken.clear(); }
                } catch (IllegalStateException e) { out.failed("the microphone could not be switched: " + e.getMessage()); return; }
                on = micOn;
            }
            if (!on) { try { Thread.sleep(50); } catch (InterruptedException e) { return; } continue; }
            int n = 0;
            while (n < BLOCK && !ending && micOn) {
                int g = mic.read(x, n, BLOCK - n);
                if (g < 0) { if (!ending) out.failed("the microphone stopped (error " + g + ")"); return; }
                n += g;
                micRead += g;
            }
            if (n < BLOCK) continue;
            byte[] b = new byte[SpeechChain.OUT_BYTES];
            voice.process(x, b, new float[SpeechChain.BLOCK]);
            int p = 0;
            for (short v : x) p = Math.max(p, Math.abs((int) v));
            micDb = Gain.db(p);
            if (!spoken.offer(b)) { spoken.poll(); spoken.offer(b); }
        }
    }

    /** The cluster's counters (once a second), read by it at that moment. */
    void heard(String answer, long nano) {
        long hw = ClusterScript.pcmField(answer, "hw_ptr"), appl = ClusterScript.pcmField(answer, "appl_ptr");
        clock.heard(sentFrames, hw, appl, copy.capturedAt(nano));
        if (voice != null && clock.latency() >= 0) voice.setClusterMs(clock.latency() / 48);
    }

    /** Four times a second: who plays inside, the originals or the copy, how loud, and is the copy in step. */
    private void follow() {
        boolean started = false;
        while (!ending) {
            try { Thread.sleep(250); } catch (InterruptedException e) { return; }
            InsideLink l = link;
            if (l == null || !l.alive()) {
                // no helper: nobody can turn the originals down, so no copy on top of them
                if (copying) { copy.audible(false); copying = false; out.log("inside: the helper is gone, the other apps play by themselves again"); }
                continue;
            }
            long now = System.nanoTime();
            // an app that forbids copying gives silence: it must not be silenced inside as well
            boolean forbidden = l.playing() > 0 && silentSince != 0 && now - silentSince > 2_000_000_000L;
            boolean want = sync && !forbidden && l.outOfReach() == 0 && clock.target() >= 0 && soundAt != 0;
            if (want && !started) { copy.volume(inside); copy.start(); started = true; clockMoves = clock.moved(); continue; }
            if (started && want) {
                double heard = copy.heardAt(now);
                if (!Double.isNaN(heard) && !copy.moving()) {
                    double should = copy.capturedAt(now) - clock.target() - trimMs * 48.0;
                    double off = should - heard;
                    insideOff = off + clock.target() - clock.latency();      // against what is really heard outside
                    boolean moved = clock.moved() != clockMoves;
                    wrong = Math.abs(off) > 48 * 12 ? wrong + 1 : 0;
                    if (moved && Math.abs(off) > 48 * 3 || !copying && Math.abs(off) > 48 * 3 || wrong >= 4) {
                        copy.move(off);
                        clockMoves = clock.moved();
                        wrong = 0;
                        continue;       // (looked at again before it is let through)
                    }
                    clockMoves = clock.moved();
                    if (!copying) {
                        copying = true;
                        copy.audible(true);
                        out.log("inside: in step with outside, " + Math.round(clock.target() / 48 + trimMs) + " ms after the app");
                    }
                }
            }
            if (!want && copying) {
                copying = false;
                copy.audible(false);
                out.log("inside: the other apps by themselves again" + (forbidden ? " (the app playing now doesn't let its sound be copied)" : ""));
            }
            l.factor(copying ? 0f : inside);
        }
    }

    boolean inStep() { return copying; }
    boolean forbidden() { InsideLink l = link; return l != null && l.playing() > 0 && silentSince != 0 && System.nanoTime() - silentSince > 2_000_000_000L; }
    int delayMs() { double t = clock.latency(); return t < 0 ? -1 : (int) Math.round(t / 48); }
    /** How far the inside is from what is heard outside at that moment, the fine-tuning aside (ms), NaN when not in step. */
    double insideOffMs() { return copying ? insideOff / 48 : Double.NaN; }

    String line() {
        return "car sound " + Math.round(inDb) + " dBFS, out " + Math.round(outDb) + " dBFS, " + delayMs() + " ms behind, fed at " + String.format(java.util.Locale.ROOT, "%+.0f", (clock.ratio() - 1) * 1e6)
                + " ppm, dropped " + dropped + ", inside " + (copying ? "in step (" + String.format(java.util.Locale.ROOT, "%+.1f", insideOffMs()) + " ms)" : link == null ? "by itself (no helper)" : "by itself");
    }

    /** Ends the threads; the others get their full volume back when the link closes. */
    void stop() {
        ending = true;
        copy.audible(false);
        InsideLink l = link;
        if (l != null) l.close();
        try { rec.stop(); } catch (IllegalStateException ignored) { }
        if (mic != null) try { mic.stop(); } catch (IllegalStateException ignored) { }
        for (Thread t : new Thread[] { capture, sender, talker, follower }) if (t != null) try { t.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        rec.release();
        copy.stop();
        queue.clear();
    }
}

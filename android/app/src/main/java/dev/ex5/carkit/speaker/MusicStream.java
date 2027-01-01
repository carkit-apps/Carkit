package dev.ex5.carkit.speaker;

import android.media.AudioRecord;
import android.os.Process;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 0.11.0: the car's sound (music, video, games) on the speaker outside, alone or with the microphone.
 *
 *   the car's sound (SoundTap, through InsideLink) -> one channel -> one loudness (AutoLevel) -> stretched a little
 *   (SyncClock) -> volume, voice -> cluster
 *
 * Inside, the apps play on by themselves, turned down by the helper if wanted; outside is a little later.
 *
 * 0.11.1: the sound comes from behind the car's volume. What was silenced inside would be silent there too, so the
 * inside cannot play a copy in step with the outside as in 0.11.0 (InsideCopy; IN_STEP below switches it on again).
 */
final class MusicStream {
    static final int BLOCK = SpeechChain.IN;

    /** The way to the cluster, and what went wrong. */
    interface Out {
        void write(byte[] b, int len) throws IOException;
        void failed(String why);
        void log(String text);
    }

    private static final int KEEP = 4;      // blocks of 8 ms

    private final Out out;
    private static final boolean IN_STEP = false;
    private final BooleanSupplier call;
    private final Supplier<String> volume;
    private volatile int again;             // counts what makes the level start afresh
    private final AutoLevel level = new AutoLevel();
    private final SpeechChain voice;
    private final AudioRecord mic;
    private final MusicMix mix = new MusicMix();
    private final SyncClock clock = new SyncClock();
    private final SyncClock.Stretch stretch = new SyncClock.Stretch();
    private final ArrayBlockingQueue<Piece> queue = new ArrayBlockingQueue<>(40);
    private final ArrayBlockingQueue<byte[]> spoken = new ArrayBlockingQueue<>(4);
    private final InsideCopy copy = new InsideCopy();
    private Thread capture, sender, talker, follower;
    private volatile boolean ending, quiet;
    private volatile InsideLink link;
    private volatile boolean copying;
    // settings, changed while it plays
    private volatile float outside = 0.36f, inside = 1f;
    private volatile boolean sync = true, micOn = true;
    private volatile int trimMs;
    // what it does, for the page and the log
    volatile long sentFrames, dropped, micRead, slowest;
    volatile float inDb = -90, outDb = -90, micDb = -90;
    private volatile long soundAt, silentSince;
    private volatile double insideOff = Double.NaN;
    private int clockMoves, wrong;

    private static final class Piece {
        final byte[] b; final float[] ref; final double input;
        Piece(byte[] b, float[] ref, double input) { this.b = b; this.ref = ref; this.input = input; }
    }

    /** voice and mic: null for the car's sound alone. volume: the volume inside (any text that changes with it). call: is there a phone call now (nothing is played outside then)? */
    MusicStream(SpeechChain voice, AudioRecord mic, BooleanSupplier call, Supplier<String> volume, Out out) {
        this.out = out;
        this.voice = voice;
        this.mic = mic;
        this.call = call;
        this.volume = volume;
    }

    void set(int outsidePct, int insidePct, boolean inStep, int trim) {
        outside = MusicMix.factor(outsidePct);
        // (never quite silent: what is silent inside cannot be heard outside either)
        inside = Math.max(0.01f, MusicMix.factor(insidePct));
        sync = IN_STEP && inStep;
        trimMs = trim;
        copy.volume(inside);
    }

    /** The microphone's part of "Both": off while the page is closed. */
    void microphone(boolean on) {
        if (mic == null || on == micOn) return;
        micOn = on;
        out.log(on ? "the microphone is on again" : "the page was left: the microphone is off, the car's sound goes on");
    }
    boolean microphoneOn() { return mic != null && micOn && !quiet; }
    boolean quiet() { return quiet; }
    boolean linked() { return link != null; }

    /** The helper runs: from now on there is sound. */
    void link(InsideLink l) { link = l; capture = thread(this::capture, "carkit-ls-capture"); }

    void start() {
        sender = thread(this::send, "carkit-ls-send");
        if (mic != null) talker = thread(this::talk, "carkit-ls-mic");
        follower = thread(this::follow, "carkit-ls-follow");
    }

    private static Thread thread(Runnable r, String name) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); return t; }

    private void capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        InsideLink l = link;
        byte[] raw = new byte[BLOCK * 8];
        IntBuffer ints = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        short[] none = new short[BLOCK * 2];
        float[] x = new float[BLOCK * 2];
        float[] mono = new float[BLOCK], fifo = new float[BLOCK * 3];
        int have = 0;
        boolean behind = true;
        int seen = again;
        DataInputStream in;
        try { in = new DataInputStream(l.sound()); } catch (IOException e) { if (!ending) out.failed("the car's sound did not start: " + e.getMessage()); return; }
        while (!ending) {
            try { in.readFully(raw); } catch (IOException e) {
                try { Thread.sleep(300); } catch (InterruptedException i) { return; }       // (the reason comes on the other line)
                String why = l.noSound();
                int more = why.indexOf(": ");
                if (more > 0) { out.log("no sound from the head unit: " + why); why = why.substring(0, more); }       // (the page gets the short one)
                if (!ending) out.failed(why.isEmpty() ? "the car's sound stopped" : why);
                return;
            }
            if (ending) return;
            // what piled up before this thread ran would only make outside later, for the whole time
            if (behind) try { if (in.available() >= raw.length) continue; behind = false; } catch (IOException e) { behind = false; }
            long now = System.nanoTime();
            for (int i = 0; i < x.length; i++) x[i] = ints.get(i) / 65536f;
            copy.push(none, BLOCK, now);        // (counts the frames)
            float peak = mix.mono(x, BLOCK, mono);
            if (again != seen) { seen = again; level.again(); }
            level.run(mono, BLOCK);
            float top0 = 0;
            for (int i = 0; i < BLOCK; i++) top0 = Math.max(top0, Math.abs(mono[i]));
            inDb = peak > 0.02f ? Math.min(0, Gain.db(Math.round(top0))) : -90;
            if (peak > 0.02f) { soundAt = now; silentSince = 0; } else if (silentSince == 0) silentSince = now;
            have = stretch.run(mono, BLOCK, clock.ratio(), fifo, have);
            while (have >= BLOCK) {
                byte[] b = new byte[BLOCK * 4];
                float[] ref = voice == null ? null : new float[SpeechChain.BLOCK];
                mix.mix(fifo, 0, BLOCK, quiet ? 0f : outside, spoken.poll(), b, ref);
                have -= BLOCK;
                System.arraycopy(fifo, BLOCK, fifo, 0, have);
                int top = 0;
                for (int i = 0; i < b.length; i += 4) top = Math.max(top, Math.abs((b[i] & 255) | (b[i + 1] << 8)));
                outDb = Gain.db(top);
                Piece k = new Piece(b, ref, stretch.input() - have);
                // full: down to a few at once, one gap instead of many (and no more delay than needed afterwards)
                if (!queue.offer(k)) { while (queue.size() > KEEP) { queue.poll(); dropped++; } queue.offer(k); }
            }
        }
    }

    private void send() {
        long sent = 0;
        try {
            while (!ending) {
                Piece k = queue.poll(200, TimeUnit.MILLISECONDS);
                if (k == null) continue;
                long t = System.nanoTime();
                out.write(k.b, k.b.length);
                slowest = Math.max(slowest, (System.nanoTime() - t) / 1_000_000);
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
            boolean may = micOn && !quiet;
            if (may != on) {
                try {
                    if (may) {
                        mic.startRecording();
                        // (the speech chain counts microphone samples against what was sent: the pause counts as if heard)
                        if (offAt != 0) micRead = before + (System.nanoTime() - offAt) * SyncClock.RATE / 1_000_000_000L;
                    } else { mic.stop(); offAt = System.nanoTime(); before = micRead; micDb = -90; spoken.clear(); }
                } catch (IllegalStateException e) { out.failed("the microphone could not be switched: " + e.getMessage()); return; }
                on = may;
            }
            if (!on) { try { Thread.sleep(50); } catch (InterruptedException e) { return; } continue; }
            int n = 0;
            while (n < BLOCK && !ending && micOn && !quiet) {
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
        int settle = 0;
        String before = volume.get();
        while (!ending) {
            try { Thread.sleep(250); } catch (InterruptedException e) { return; }
            // the volume inside was turned: matched at once, and again for 1.5 s (the car's own fade, the way of the sound)
            String vol = volume.get();
            boolean turned = !java.util.Objects.equals(vol, before);
            if (turned) settle = 7;
            if (settle > 0) { settle--; again++; }
            before = vol;
            boolean q = call.getAsBoolean();
            if (q != quiet) { quiet = q; out.log(q ? "a phone call: silent outside" : "the call is over: it plays outside again"); }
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
                + " ppm, dropped " + dropped + ", sending took at most " + slowest + " ms, inside " + (copying ? "in step (" + String.format(java.util.Locale.ROOT, "%+.1f", insideOffMs()) + " ms)" : link == null ? "by itself (no helper)" : "by itself")
                + ", raised by " + Math.round(level.gainDb()) + " dB";
    }

    /** Ends the threads; the others get their full volume back when the link closes. */
    void stop() {
        ending = true;
        copy.audible(false);
        InsideLink l = link;
        if (l != null) l.close();
        if (mic != null) try { mic.stop(); } catch (IllegalStateException ignored) { }
        for (Thread t : new Thread[] { capture, sender, talker, follower }) if (t != null) try { t.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        copy.stop();
        queue.clear();
    }
}

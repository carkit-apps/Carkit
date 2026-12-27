package dev.ex5.carkit.speaker;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;

import java.util.Arrays;

/**
 * 0.11.0: the car's sound played again inside, later: as late as the speaker outside is (the other players are silent
 * meanwhile, InsideLink). Android says when a frame is really heard (AudioTimestamp), so the delay counts the head
 * unit's own way to the speakers too.
 */
final class InsideCopy {
    private static final int RATE = 48000, RING = RATE * 6, CHUNK = 480, JUMPS = 32;
    private final short[] ring = new short[RING * 2];
    private volatile long captured;
    /** frames captured less the time (in frames), smoothed: Android hands the sound over in uneven lumps. */
    private volatile double ahead = Double.NaN;
    private final long[] jumpAt = new long[JUMPS];
    private final double[] jumpTo = new double[JUMPS];
    private int jumps;
    private AudioTrack track;
    private Thread thread;
    private volatile boolean run;
    private volatile float volume = 1f;
    private volatile boolean audible;
    private volatile long jumpBy = Long.MIN_VALUE;
    private long written, pos;

    /** The capture: frames stereo frames, read at nano. */
    void push(short[] x, int frames, long nano) {
        int at = (int) (captured % RING), a = Math.min(frames, RING - at);
        System.arraycopy(x, 0, ring, at * 2, a * 2);
        if (a < frames) System.arraycopy(x, a * 2, ring, 0, (frames - a) * 2);
        captured += frames;
        double now = captured - nano * (RATE / 1e9), was = ahead;
        ahead = Double.isNaN(was) || Math.abs(now - was) > RATE / 10.0 ? now : was + 0.01 * (now - was);
    }

    /** The frames of the car's sound captured at that moment. */
    double capturedAt(long nano) { return ahead + nano * (RATE / 1e9); }

    void start() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min, RATE / 10 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build();
        run = true;
        pos = captured;
        jumpAt[0] = 0; jumpTo[0] = pos; jumps = 1;
        track.play();
        thread = new Thread(this::loop, "carkit-ls-inside");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        short[] b = new short[CHUNK * 2];
        float g = 0;
        while (run) {
            long by = jumpBy;
            boolean jump = by != Long.MIN_VALUE;
            // a jump is made in silence: this chunk fades out, the next one starts at the new place
            float want = audible && !jump ? volume : 0f;
            long p = pos;
            if (p < 0 || p + CHUNK > captured || p < captured - RING + CHUNK) Arrays.fill(b, (short) 0);
            else for (int i = 0; i < CHUNK; i++) {
                int r = (int) ((p + i) % RING) * 2;
                float k = g + (want - g) * i / CHUNK;
                b[2 * i] = (short) (ring[r] * k);
                b[2 * i + 1] = (short) (ring[r + 1] * k);
            }
            g = want;
            int n = track.write(b, 0, b.length);
            if (n < 0) return;
            written += n / 2;
            pos += n / 2;
            if (jump) synchronized (this) {
                pos += by;
                jumpBy = Long.MIN_VALUE;
                jumpAt[jumps % JUMPS] = written;
                jumpTo[jumps % JUMPS] = pos;
                jumps++;
            }
        }
    }

    /** The position in the car's sound heard inside at that moment, or NaN while Android cannot say. */
    double heardAt(long nano) {
        AudioTrack t = track;
        AudioTimestamp ts = new AudioTimestamp();
        if (t == null || !run) return Double.NaN;
        double w;
        if (t.getTimestamp(ts) && ts.framePosition > 0) w = ts.framePosition + (nano - ts.nanoTime) * (RATE / 1e9);
        else return Double.NaN;
        synchronized (this) {
            for (int j = jumps - 1; j >= Math.max(0, jumps - JUMPS); j--) if (jumpAt[j % JUMPS] <= w) return jumpTo[j % JUMPS] + w - jumpAt[j % JUMPS];
        }
        return Double.NaN;
    }

    /** Heard from now on this many frames further on (less than 0: later). */
    void move(double frames) { jumpBy = Math.round(frames); }
    boolean moving() { return jumpBy != Long.MIN_VALUE; }
    void volume(float v) { volume = v; }
    void audible(boolean on) { audible = on; }
    boolean audible() { return audible; }

    void stop() {
        run = false;
        AudioTrack t = track;
        if (t != null) try { t.pause(); t.flush(); } catch (IllegalStateException ignored) { }
        if (thread != null) try { thread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (t != null) t.release();
        track = null;
    }
}
